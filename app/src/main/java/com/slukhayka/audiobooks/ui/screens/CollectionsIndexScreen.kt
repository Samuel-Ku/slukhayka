package com.slukhayka.audiobooks.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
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
import com.slukhayka.audiobooks.data.collections.withCoverFallback
import com.slukhayka.audiobooks.data.collections.CollectionMatcher
import com.slukhayka.audiobooks.data.source.GlobalSearchResult
import com.slukhayka.audiobooks.ui.MainViewModel
import com.slukhayka.audiobooks.ui.components.CatalogCoverImage
import com.slukhayka.audiobooks.ui.components.paperink.HorizonCover
import com.slukhayka.audiobooks.ui.components.BookCoverSemantics
import com.slukhayka.audiobooks.ui.components.EmptyState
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
                books = selected.books.map { matched ->
                    catalogueBooksByKey[matched.key]?.let { canonical ->
                        canonical.copy(result = canonical.result.withCoverFallback(matched.coverImageUrl))
                    } ?: DiscoveryCollectionBook(matched)
                },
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

            LazyVerticalGrid(
                columns = GridCells.Adaptive(if (LocalDensity.current.fontScale > 1.3f) 264.dp else 134.dp),
                modifier = bodyModifier.testTag("collections_index_screen"),
                contentPadding = PaddingValues(
                    start = PaperInkDimens.SpacePage, end = PaperInkDimens.SpacePage,
                    top = 12.dp, bottom = AppDimens.SpaceAboveMiniPlayer,
                ),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                items(collections, key = { it.id }) { collection ->
                    CollectionTile(collection, onOpen = { selectedCollectionId = collection.id }, onBookClick = onBookClick)
                }
            }
        }
        if (onIndexBackClick == null) indexContent(modifier)
        else IndexScreenScaffold(title = stringResource(R.string.collections_index_title),
            onBackClick = onIndexBackClick) { padding -> indexContent(modifier.padding(padding)) }
    }
}

/** Open the complete list from the artwork, or go straight to the featured book. */
@Composable
private fun CollectionTile(
    collection: CollectionMatcher.MatchedCollection,
    onOpen: () -> Unit,
    onBookClick: (GlobalSearchResult) -> Unit,
) {
    val featured = collection.books.firstOrNull { !it.coverImageUrl.isNullOrBlank() }
        ?: collection.books.firstOrNull()
    Column {
        Box(
            modifier = Modifier.fillMaxWidth().heightIn(min = 128.dp)
                .clip(RoundedCornerShape(18.dp))
                .testTag("collection_see_all_${collection.id}")
                .semantics(mergeDescendants = true) { heading() }
                .clickable(role = Role.Button, onClickLabel = stringResource(R.string.collection1826_see_all), onClick = onOpen),
            contentAlignment = Alignment.BottomStart,
        ) {
            if (featured?.coverImageUrl.isNullOrBlank()) {
                HorizonCover(collection.name, Modifier.matchParentSize(), printed = false)
            } else {
                CatalogCoverImage(
                    coverImageUrl = featured?.coverImageUrl, title = collection.name,
                    semantics = BookCoverSemantics.Decorative, modifier = Modifier.matchParentSize(),
                )
            }
            Box(Modifier.matchParentSize().background(Brush.verticalGradient(
                0f to Color.Transparent, 0.6f to Color.Black.copy(alpha = 0.6f), 1f to Color.Black.copy(alpha = 0.9f),
            )))
            Column(Modifier.padding(start = 14.dp, end = 12.dp, top = 44.dp, bottom = 12.dp)) {
                Text(collection.name, style = PaperInkType.BodyStrong, color = Color.White)
                Text(
                    pluralStringResource(R.plurals.collection_book_count, collection.books.size, collection.books.size),
                    style = PaperInkType.Meta, color = Color.White.copy(alpha = 0.88f),
                )
            }
        }
        featured?.let { book ->
            Row(
                modifier = Modifier.fillMaxWidth()
                    .testTag("collection_book_${book.key.hashCode()}")
                    .clickable(role = Role.Button, onClickLabel = stringResource(R.string.a11y_open_work, book.title)) {
                        onBookClick(book)
                    }
                    .heightIn(min = PaperInkDimens.TouchTarget)
                    .padding(vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(book.title, style = PaperInkType.Meta, color = MaterialTheme.colorScheme.onSurface, maxLines = 2,
                    overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                Icon(PaperInkIcons.ChevronRight, contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}
