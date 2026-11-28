package com.slukhayka.audiobooks.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.slukhayka.audiobooks.R
import com.slukhayka.audiobooks.ui.icons.PaperInkIcons
import com.slukhayka.audiobooks.data.collections.CollectionMatcher
import com.slukhayka.audiobooks.data.source.GlobalSearchResult
import com.slukhayka.audiobooks.ui.MainViewModel
import com.slukhayka.audiobooks.ui.components.AppSectionHeader
import com.slukhayka.audiobooks.ui.components.EmptyState
import com.slukhayka.audiobooks.ui.components.PosterCard
import com.slukhayka.audiobooks.ui.components.IndexScreenScaffold
import com.slukhayka.audiobooks.ui.theme.*
import kotlinx.coroutines.launch

/**
 * spec-28 (#190) — the «Колекції» index: every matched smart collection
 * (Нобелівські лауреати, Шевченківська премія, Букер, live lists) with its
 * books. Pushed from the Огляд nav row; tapping a book resolves-and-plays it
 * exactly like the inline collection cards — the move changes location, not
 * behaviour.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CollectionsIndexScreen(
    viewModel: MainViewModel,
    onBackClick: () -> Unit,
    onBookClick: (GlobalSearchResult) -> Unit,
    collectionScopeId: String = "personal",
    onSearchAll: ((String) -> Unit)? = null,
    onOpenEdition: ((GlobalSearchResult, String) -> Unit)? = null,
    onHideCompletedChange: (Boolean) -> Unit = {},
    sourceCatalog: com.slukhayka.audiobooks.data.catalog.SourceCatalog = viewModel.sourceCatalog,
) {
    val collections by viewModel.collectionsIndex.collectAsState()
    val scope = rememberCoroutineScope()
    val cards = rememberCatalogueCollectionBooks(sourceCatalog,
        collections.flatMap { it.books }.map { it.key }.distinct())
    val finished by sourceCatalog.finishedCatalogueKeys.collectAsState(initial = emptySet())
    val actionState by viewModel.catalogCardActionState.collectAsState()

    CollectionsIndexContent(
        collections = collections,
        collectionScopeId = collectionScopeId,
        catalogueBooksByKey = cards.mapValues { (_, card) ->
            val canonicalWorkId = card.result.catalogWorkId?.takeIf(String::isNotBlank)
            card.copy(completed = if (canonicalWorkId != null) canonicalWorkId in finished
                else card.result.key in finished || card.result.mergeKey.takeIf(String::isNotBlank)?.let { it in finished } == true)
        },
        onSearchAll = onSearchAll,
        onOpenEdition = onOpenEdition,
        onHideCompletedChange = onHideCompletedChange,
        actionState = actionState,
        onOpenBrowser = { viewModel.openCatalogBrowserRequired() },
        onBookClick = onBookClick,
        // #1606 — the honest next action for an empty index: the same
        // union refresh the Огляд composition runs.
        onRefreshCatalog = {
            scope.launch {
                sourceCatalog.refreshUnifiedCatalog()
            }
        },
        modifier = Modifier.fillMaxSize(),
        onIndexBackClick = onBackClick
    )
}

/**
 * The collection index and its complete lists. Each list keeps its search,
 * filters and scroll state independently; fixture inputs need no ViewModel.
 */
@Composable
fun CollectionsIndexContent(
    collections: List<CollectionMatcher.MatchedCollection>,
    onBookClick: (GlobalSearchResult) -> Unit,
    onRefreshCatalog: () -> Unit,
    modifier: Modifier = Modifier,
    collectionScopeId: String = "personal",
    catalogueBooksByKey: Map<String, DiscoveryCollectionBook> = emptyMap(),
    onSearchAll: ((String) -> Unit)? = null,
    onOpenEdition: ((GlobalSearchResult, String) -> Unit)? = null,
    onHideCompletedChange: (Boolean) -> Unit = {},
    actionState: com.slukhayka.audiobooks.ui.catalog.CatalogCardActionState = com.slukhayka.audiobooks.ui.catalog.CatalogCardActionState.Idle,
    onOpenBrowser: () -> Unit = {},
    onIndexBackClick: (() -> Unit)? = null,
) {
    var selectedCollectionId by rememberSaveable(collectionScopeId) { mutableStateOf<String?>(null) }
    val stateHolder = rememberSaveableStateHolder()
    val selected = collections.firstOrNull { it.id == selectedCollectionId }
    if (selected != null) {
        stateHolder.SaveableStateProvider("${collectionScopeId}_${selected.id}") {
            DiscoveryCollectionScreen(
                title = selected.name,
                books = selected.books.map { catalogueBooksByKey[it.key] ?: DiscoveryCollectionBook(it) },
                onBackClick = { selectedCollectionId = null }, onBookClick = onBookClick,
                onSearchAll = onSearchAll, collectionId = "${collectionScopeId}_${selected.id}",
                onOpenEdition = onOpenEdition, onHideCompletedChange = onHideCompletedChange,
                actionState = actionState, onOpenBrowser = onOpenBrowser,
            )
        }
        androidx.activity.compose.BackHandler { selectedCollectionId = null }
        return
    }
    stateHolder.SaveableStateProvider("${collectionScopeId}_index") {
        val indexContent: @Composable (Modifier) -> Unit = content@ { bodyModifier ->
    if (collections.isEmpty()) {
        // No matched collections: the shared index placeholder, never a crash
        // — the union may simply not have synced yet (spec-28 #202). #1606:
        // an empty index must offer the way out, not just tell the listener to
        // wait; one action, the same union refresh the Огляд runs.
        EmptyState(
            icon = PaperInkIcons.Book,
            title = stringResource(R.string.collections_index_empty),
            body = "",
            modifier = bodyModifier.testTag("collections_index_screen"),
            actions = {
                TextButton(onClick = onRefreshCatalog) {
                    Text(stringResource(R.string.collections_index_refresh))
                }
            }
        )
        return@content
    }

    LazyColumn(
        modifier = bodyModifier.testTag("collections_index_screen"),
        contentPadding = PaddingValues(bottom = AppDimens.SpaceAboveMiniPlayer, top = 8.dp)
    ) {
        collections.forEach { collection ->
            item(key = "header_${collection.id}") {
                Box(Modifier.semantics(mergeDescendants = true) { heading() }) {
                    AppSectionHeader(title = collection.name,
                        count = pluralStringResource(R.plurals.collection_book_count, collection.books.size, collection.books.size),
                        action = {
                        TextButton(onClick = { selectedCollectionId = collection.id },
                            modifier = Modifier.testTag("collection_see_all_${collection.id}")) {
                            Text(stringResource(R.string.collection1826_see_all), maxLines = 1, softWrap = false,
                                modifier = Modifier.horizontalScroll(rememberScrollState()))
                        }
                    })
                }
            }
            item(key = "row_${collection.id}") {
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    items(collection.books, key = { it.key }) { result ->
                        // v1.4 C2 (ADR-0033): the canonical PosterCard; the
                        // index carries no action state — plain card contract.
                        PosterCard(
                            result = result,
                            onClick = { onBookClick(result) },
                            testTag = "collection_book_${result.key.hashCode()}"
                        )
                    }
                }
            }
        }
    }
        }
        if (onIndexBackClick == null) indexContent(modifier)
        else IndexScreenScaffold(title = stringResource(R.string.collections_index_title),
            onBackClick = onIndexBackClick) { padding -> indexContent(modifier.padding(padding)) }

}
}
