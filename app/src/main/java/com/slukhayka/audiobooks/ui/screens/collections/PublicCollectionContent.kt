package com.slukhayka.audiobooks.ui.screens.collections

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.slukhayka.audiobooks.R
import com.slukhayka.audiobooks.data.collections.CollectionRating
import com.slukhayka.audiobooks.data.collections.PublishedCollection
import com.slukhayka.audiobooks.data.collections.PublishedCollectionItem
import com.slukhayka.audiobooks.ui.screens.ReviewStarsRow
import com.slukhayka.audiobooks.ui.screens.CollectionAvailability
import com.slukhayka.audiobooks.ui.isBrandPlaceholderAuthor
import com.slukhayka.audiobooks.ui.screens.DiscoveryCollectionBody
import com.slukhayka.audiobooks.ui.screens.DiscoveryCollectionBook
import com.slukhayka.audiobooks.ui.components.compactGenreLabel
import com.slukhayka.audiobooks.ui.components.MetadataChip
import com.slukhayka.audiobooks.ui.components.accessibilityPane
import com.slukhayka.audiobooks.ui.screens.CatalogCardStatus
import com.slukhayka.audiobooks.ui.catalog.CatalogCardActionState
import com.slukhayka.audiobooks.data.db.AudiobookEntity
import com.slukhayka.audiobooks.data.source.GlobalSearchResult

/**
 * Spec-51 (#692/#694) — someone else's VISIBLE collection, as a listener reads
 * it.
 *
 * It is deliberately read-only: the composition is shown with its curator's
 * pseudonym (never a uid), and the only actions are the rating stars — hidden
 * on the author's OWN collection, because an author never rates themselves —
 * and «Зберегти собі» (#695), which creates the reader's OWN local copy.
 * Editing belongs to the owner.
 */
@Composable
fun PublicCollectionContent(
    collection: PublishedCollection,
    originalAvailableLocally: Boolean,
    onSaveForYou: () -> Unit,
    modifier: Modifier = Modifier,
    /** The listener's own stars, or null when they have not voted. */
    myStars: Int? = null,
    /** The viewer IS the curator: no self-rating, only the read surface. */
    isOwn: Boolean = false,
    onVote: (Int) -> Unit = {},
    /** #696 — complain about someone else's collection; null hides the action. */
    onReport: (() -> Unit)? = null,
    /** #696 — the author's only action on a HIDDEN own collection. */
    onDelete: (() -> Unit)? = null,
    availableBooks: List<AudiobookEntity> = emptyList(),
    completedWorkKeys: Set<String>? = null,
    catalogueBooksById: Map<String, DiscoveryCollectionBook> = emptyMap(),
    onSearchAll: ((String) -> Unit)? = null,
    onOpenBook: ((String) -> Unit)? = null,
    onHideCompletedChange: (Boolean) -> Unit = {},
    onOpenEdition: ((GlobalSearchResult, String) -> Unit)? = null,
    actionState: CatalogCardActionState = CatalogCardActionState.Idle,
    onOpenBrowser: () -> Unit = {},
    onOpenMember: ((DiscoveryCollectionBook, String?) -> Unit)? = null
) {
    val composition = collection.items.ifEmpty {
        collection.bookIds.mapIndexed { index, bookId ->
            PublishedCollectionItem(bookId = bookId, reason = collection.reasons.getOrElse(index) { "" })
        }
    }
    val positions = composition.mapIndexed { index, item -> item.bookId to index }.toMap()
    val availableById = availableBooks.associateBy { it.id }
    val displayBooks = composition.map { item ->
        collectionDisplayBook(item.bookId, availableById, catalogueBooksById, completedWorkKeys,
            item.title, item.author, item.coverUrl)
    }
    DiscoveryCollectionBody(
        title = collection.title, books = displayBooks,
        collectionId = "public_${collection.authorId}_${collection.collectionId}",
        onBookClick = onOpenBook?.let { open -> { card -> open(card.key) } },
        onOpenMember = onOpenMember,
        canOpenBook = { it.libraryBook != null || it.result.sources.isNotEmpty() },
        onSearchAll = onSearchAll,
        onHideCompletedChange = onHideCompletedChange,
        onOpenEdition = onOpenEdition,
        actionState = actionState, onOpenBrowser = onOpenBrowser,
        headerContent = {
        Text(
            text = stringResource(R.string.collection_by_pseudonym, collection.pseudonym),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier
                .padding(horizontal = 16.dp)
                .testTag("public_collection_curator")
        )
        if (collection.description.isNotBlank()) {
            Text(
                text = collection.description,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier
                    .padding(horizontal = 16.dp)
                    .testTag("public_collection_description")
            )
        }
        Spacer(Modifier.height(8.dp))
        Text(
            text = pluralStringResource(
                R.plurals.collection_book_count,
                collection.bookIds.size,
                collection.bookIds.size
            ),
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier
                .padding(horizontal = 16.dp)
                .testTag("public_collection_count")
        )
        },
        rowContent = { card, open, details, availableOffline, rowActionState ->
            val index = positions.getValue(card.key)
            val item = composition[index]
            val displayAuthor = card.result.author.takeUnless(::isBrandPlaceholderAuthor).orEmpty()
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .then(if (open != null) Modifier.clickable(role = Role.Button, onClick = open) else Modifier)
                        .padding(horizontal = 16.dp, vertical = 4.dp)
                        .testTag("public_collection_item_$index"),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    // #692 — the frozen cover snapshot, when the curator's book
                    // had a real one; nothing is drawn otherwise.
                    card.result.coverImageUrl?.let { url ->
                        Box(
                            modifier = Modifier
                                .size(48.dp)
                                .clip(MaterialTheme.shapes.small)
                                .testTag("public_collection_item_cover_$index")
                        ) {
                            AsyncImage(
                                model = url,
                                contentDescription = null,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize()
                            )
                        }
                        Spacer(Modifier.width(8.dp))
                    }
                    Column(Modifier.weight(1f)) {
                        if (card.result.title.isNotBlank()) {
                            Text(
                                text = card.result.title,
                                style = MaterialTheme.typography.bodyLarge,
                                modifier = Modifier.testTag("public_collection_item_title_$index")
                            )
                        } else {
                            Text(
                                text = stringResource(R.string.collection_item_unknown),
                                style = MaterialTheme.typography.bodyLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.testTag("public_collection_item_title_$index")
                            )
                        }
                        if (displayAuthor.isNotBlank()) {
                            Text(
                                text = displayAuthor,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        if (card.genres.isNotEmpty()) Text(compactGenreLabel(card.genres.joinToString(" · ")))
                        details?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                        if (card.completed) MetadataChip(text = stringResource(R.string.collection1826_completed))
                        CollectionAvailability(availableOffline)
                        CatalogCardStatus(card.result.key, rowActionState, onOpenBrowser)
                        if (item.reason.isNotBlank()) {
                            Text(
                                text = item.reason,
                                style = MaterialTheme.typography.bodyMedium
                            )
                        }
                    }
                }
        },
        footerContent = {
        // #694 — the real average with its vote count, or an honest absence:
        // nobody rated it, so nobody is shown a fabricated zero.
        val average = CollectionRating.average(collection.ratingSum, collection.ratingCount)
        if (average != null) {
            // F21: one shared line (icon + value), not a second «★» text.
            CollectionRatingLine(
                average = average,
                ratingCount = collection.ratingCount,
                modifier = Modifier
                    .padding(horizontal = 16.dp)
                    .testTag("public_collection_average"),
            )
        } else {
            Text(
                text = stringResource(R.string.collection_no_ratings),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .padding(horizontal = 16.dp)
                    .testTag("public_collection_no_ratings")
            )
        }
        if (isOwn && collection.hidden) {
            // #696 — the author sees WHY their collection is gone and gets no
            // save/fork action on it; the community verdict is final.
            Text(
                text = stringResource(R.string.collection_hidden_by_reports),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier
                    .padding(horizontal = 16.dp)
                    .testTag("public_collection_hidden_notice")
            )
            if (onDelete != null) {
                TextButton(
                    onClick = onDelete,
                    modifier = Modifier
                        .padding(horizontal = 8.dp)
                        .testTag("public_collection_delete")
                ) {
                    Text(stringResource(R.string.collection_delete))
                }
            }
        }
        if (!isOwn) {
            Spacer(Modifier.height(8.dp))
            Text(
                text = stringResource(R.string.collection_your_rating),
                style = MaterialTheme.typography.labelLarge,
                modifier = Modifier
                    .padding(horizontal = 16.dp)
                    .testTag("public_collection_your_rating")
            )
            ReviewStarsRow(
                rating = myStars ?: 0,
                interactive = true,
                onRatingChange = onVote
            )
            if (onReport != null) {
                TextButton(
                    onClick = onReport,
                    modifier = Modifier
                        .padding(horizontal = 8.dp)
                        .testTag("public_collection_report")
                ) {
                    Text(stringResource(R.string.collection_report))
                }
            }
        }
        if (!(isOwn && collection.hidden)) {
            Spacer(Modifier.height(12.dp))
            SaveCollectionForYouButton(
                originalAvailableLocally = originalAvailableLocally,
                onSave = onSaveForYou,
                modifier = Modifier.padding(horizontal = 16.dp)
            )
        }
        Spacer(Modifier.height(12.dp))
        },
        frame = { shown, total, content ->
            Column(modifier.fillMaxWidth().accessibilityPane(collection.title).testTag("public_collection_content")) {
                Text(collection.title, style = MaterialTheme.typography.titleLarge,
                    maxLines = 2, modifier = Modifier.padding(horizontal = 16.dp)
                        .semantics { heading() }.testTag("public_collection_title"))
                Text(stringResource(R.string.collection1826_results, shown, total),
                    modifier = Modifier.padding(horizontal = 16.dp))
                content()
            }
        },
    )
}
