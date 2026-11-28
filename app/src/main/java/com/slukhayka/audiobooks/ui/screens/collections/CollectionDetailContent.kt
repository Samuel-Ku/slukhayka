package com.slukhayka.audiobooks.ui.screens.collections

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.slukhayka.audiobooks.R
import com.slukhayka.audiobooks.data.collections.ListenerCollection
import com.slukhayka.audiobooks.data.db.AudiobookEntity
import com.slukhayka.audiobooks.ui.components.BookRow
import com.slukhayka.audiobooks.ui.components.MetadataChip
import com.slukhayka.audiobooks.ui.components.accessibilityPane
import com.slukhayka.audiobooks.ui.screens.DiscoveryCollectionBody
import com.slukhayka.audiobooks.ui.screens.DiscoveryCollectionBook
import com.slukhayka.audiobooks.data.source.GlobalSearchResult
import com.slukhayka.audiobooks.ui.catalog.CatalogCardActionState
import com.slukhayka.audiobooks.ui.screens.CatalogCardStatus
import com.slukhayka.audiobooks.ui.screens.CollectionAvailability
import com.slukhayka.audiobooks.ui.isBrandPlaceholderAuthor

/**
 * Spec-51 (#690) — one own collection: its composition in INSERTION order with
 * each book's reason, plus editing and a delete that asks first.
 *
 * Deleting is destructive, so the confirmation is part of this seam: cancelling
 * must destroy nothing (it only closes the dialog), and only the explicit
 * confirm reaches [onDelete].
 */
@Composable
fun CollectionDetailContent(
    collection: ListenerCollection,
    onRemoveBook: (bookId: String) -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier,
    /**
     * #1505 — the stored position keeps only `bookId` (spec 2026-09-10), so the
     * name is resolved at render time from the local library; a book outside it
     * falls back to a human line, never the raw id.
     */
    booksById: Map<String, AudiobookEntity> = emptyMap(),
    onOpenBook: (bookId: String) -> Unit = {},
    /**
     * #1154 — reports the INTENT to publish. The confirmation itself belongs to
     * the caller, so this stays a presenter: it never publishes anything by
     * being rendered.
     */
    onPublish: () -> Unit = {},
    onSearchAll: ((String) -> Unit)? = null,
    completedWorkKeys: Set<String>? = null,
    catalogueBooksById: Map<String, DiscoveryCollectionBook> = emptyMap(),
    onHideCompletedChange: (Boolean) -> Unit = {},
    onOpenEdition: ((GlobalSearchResult, String) -> Unit)? = null,
    actionState: CatalogCardActionState = CatalogCardActionState.Idle,
    onOpenBrowser: () -> Unit = {},
) {
    var confirmingDelete by remember { mutableStateOf(false) }

    val displayBooks = collection.items.map { item ->
        collectionDisplayBook(item.bookId, booksById, catalogueBooksById, completedWorkKeys)
    }
    val reasons = collection.items.associate { it.bookId to it.reason }
    DiscoveryCollectionBody(
        title = collection.title,
        books = displayBooks,
        collectionId = "own_${collection.id}",
        onBookClick = { onOpenBook(it.key) },
        canOpenBook = { it.libraryBook != null || it.result.sources.isNotEmpty() },
        onSearchAll = onSearchAll,
        onHideCompletedChange = onHideCompletedChange,
        onOpenEdition = onOpenEdition,
        actionState = actionState, onOpenBrowser = onOpenBrowser,
        headerContent = {
            if (collection.description.isNotBlank()) Text(
                text = collection.description,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(horizontal = 16.dp).testTag("collection_description"),
            )
        },
        emptyContent = if (collection.items.isEmpty()) {
            { Text(stringResource(R.string.collection_detail_empty),
                modifier = Modifier.padding(horizontal = 16.dp).testTag("collection_empty")) }
        } else null,
        rowContent = { card, open, details, availableOffline, rowActionState ->
            BookRow(
                title = card.result.title.ifBlank { stringResource(R.string.collection_item_unknown) },
                book = card.libraryBook, author = card.result.author.takeUnless(::isBrandPlaceholderAuthor),
                coverUrl = card.result.coverImageUrl,
                genre = card.genres.joinToString(" · ").takeIf(String::isNotBlank),
                stats = details,
                badges = if (card.completed) {
                    { MetadataChip(text = stringResource(R.string.collection1826_completed)) }
                } else null,
                stateDescription = if (card.completed) stringResource(R.string.collection1826_completed) else null,
                onClick = open,
                testTag = "collection_item_${card.key}",
                trailing = {
                    TextButton(onClick = { onRemoveBook(card.key) },
                        modifier = Modifier.heightIn(min = 48.dp).testTag("collection_item_remove_${card.key}")) {
                        Text(stringResource(R.string.collection_remove_book))
                    }
                },
                footnote = {
                    CollectionAvailability(availableOffline)
                    CatalogCardStatus(card.result.key, rowActionState, onOpenBrowser)
                    reasons[card.key]?.takeIf(String::isNotBlank)?.let { Text(it) }
                },
            )
        },
        footerContent = {
        Spacer(Modifier.height(12.dp))
        // #1154 — publishing is the point of a collection being public, and
        // until now there was no way to reach it: the sheet, the preview model
        // and the store call all existed, and nothing called any of them.
        TextButton(
            onClick = onPublish,
            modifier = Modifier
                .padding(horizontal = 16.dp)
                .heightIn(min = 48.dp)
                .testTag("collection_publish")
        ) { Text(stringResource(R.string.collection_publish)) }
        TextButton(
            onClick = { confirmingDelete = true },
            modifier = Modifier
                .padding(horizontal = 16.dp)
                .heightIn(min = 48.dp)
                .testTag("collection_delete")
        ) { Text(stringResource(R.string.collection_delete)) }
        },
        frame = { shown, total, content ->
            Column(modifier.fillMaxWidth().accessibilityPane(collection.title).testTag("collection_detail")) {
                Text(collection.title, style = MaterialTheme.typography.titleLarge,
                    maxLines = 2, modifier = Modifier.padding(horizontal = 16.dp)
                        .semantics { heading() }.testTag("collection_title"))
                Text(stringResource(R.string.collection1826_results, shown, total),
                    modifier = Modifier.padding(horizontal = 16.dp))
                content()
            }
        },
    )

    if (confirmingDelete) {
        AlertDialog(
            onDismissRequest = { confirmingDelete = false },
            title = { Text(stringResource(R.string.collection_delete_title)) },
            text = { Text(stringResource(R.string.collection_delete_body, collection.title)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmingDelete = false
                        onDelete()
                    },
                    modifier = Modifier.testTag("collection_delete_confirm")
                ) { Text(stringResource(R.string.collection_delete_confirm)) }
            },
            dismissButton = {
                TextButton(
                    onClick = { confirmingDelete = false },
                    modifier = Modifier.testTag("collection_delete_cancel")
                ) { Text(stringResource(R.string.collection_cancel)) }
            }
        )
    }
}
