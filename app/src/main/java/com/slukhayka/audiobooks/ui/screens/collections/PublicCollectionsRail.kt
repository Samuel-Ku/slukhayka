package com.slukhayka.audiobooks.ui.screens.collections

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.layout.Row
import androidx.compose.ui.Alignment
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.slukhayka.audiobooks.R
import com.slukhayka.audiobooks.data.achievements.ShowcaseAwardSnapshot
import com.slukhayka.audiobooks.ui.icons.PaperInkIcon
import com.slukhayka.audiobooks.ui.icons.PaperInkIcons
import com.slukhayka.audiobooks.ui.icons.PaperInkIconSizes
import com.slukhayka.audiobooks.ui.components.EmptyStateRow
import com.slukhayka.audiobooks.ui.theme.PaperInkDimens
import java.util.Locale

/** The real average line, or the honest absence — one rule for every surface. */
@Composable
internal fun CollectionRatingLine(
    average: Double?,
    ratingCount: Int,
    modifier: Modifier = Modifier
) {
    if (average != null) {
        val votes = pluralStringResource(R.plurals.library_rating_votes, ratingCount, ratingCount)
        Row(modifier = modifier, verticalAlignment = Alignment.CenterVertically) {
            // F21: the star used to be the Onest character «★» inside a Text,
            // so it never matched the icon next to it and changed weight with
            // the font scale. The family glyph keeps one weight with the rows
            // that already use `PaperInkIcons.Star`.
            PaperInkIcon(
                imageVector = PaperInkIcons.Star,
                contentDescription = null,
                size = PaperInkIconSizes.Inline,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.width(4.dp))
            Text(
                text = String.format(Locale.US, "%.1f · %s", average, votes),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    } else {
        Text(
            text = stringResource(R.string.collection_no_ratings),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = modifier
        )
    }
}

/**
 * Spec-51 (#693) — «Добірки слухачів» on the Listen screen: the top public
 * collections by the SAME [com.slukhayka.audiobooks.data.collections.CollectionRanking]
 * the book-page block uses. Hidden collections never reach this list (the read
 * path filters them), and no rows means no rail at all.
 */
@Composable
fun PublicCollectionsRail(
    rows: List<CollectionWithBookRow>,
    onOpen: (String) -> Unit,
    onOpenCurator: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    if (rows.isEmpty()) return

    Column(
        modifier = modifier
            .fillMaxWidth()
            .testTag("public_collections_rail")
    ) {
        Text(
            text = stringResource(R.string.collections_rail_title),
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier
                .padding(horizontal = PaperInkDimens.SpacePage)
                .semantics { heading() }
        )
        Spacer(Modifier.height(8.dp))
        LazyRow(
            contentPadding = PaddingValues(horizontal = PaperInkDimens.SpacePage),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            items(rows, key = { it.documentId }) { row ->
                Column(
                    modifier = Modifier
                        .width(200.dp)
                        .heightIn(min = 48.dp)
                        .clip(MaterialTheme.shapes.medium)
                        .clickable { onOpen(row.documentId) }
                        .testTag("rail_collection_${row.documentId}")
                ) {
                    Text(
                        text = row.title,
                        style = MaterialTheme.typography.bodyLarge,
                        maxLines = 2
                    )
                    TextButton(
                        onClick = { onOpenCurator(row.authorId) },
                        modifier = Modifier.testTag("rail_curator_${row.documentId}")
                    ) {
                        Text(stringResource(R.string.collection_by_pseudonym, row.pseudonym))
                    }
                    CollectionRatingLine(average = row.average, ratingCount = row.ratingCount)
                }
            }
        }
    }
}

/**
 * Spec-51 (#693) — a curator's profile: the pseudonym as a heading, the awards
 * they chose to show, and that curator's VISIBLE collections. With nothing
 * visible the profile says so honestly instead of rendering an empty shelf.
 */
@Composable
fun CuratorProfileContent(
    pseudonym: String,
    rows: List<CollectionWithBookRow>,
    onOpen: (String) -> Unit,
    modifier: Modifier = Modifier,
    /**
     * #705 (T7) — the awards the curator published, in the order they pinned
     * them. Empty is the honest default: a listener who never published a
     * showcase has none, and neither has one with no profile to put it on.
     */
    showcase: List<ShowcaseAwardSnapshot> = emptyList()
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .testTag("curator_profile")
    ) {
        Text(
            text = pseudonym,
            style = MaterialTheme.typography.titleLarge,
            modifier = Modifier
                .padding(horizontal = 16.dp)
                .semantics { heading() }
                .testTag("curator_profile_pseudonym")
        )
        Spacer(Modifier.height(8.dp))
        if (rows.isEmpty()) {
            // spec-46 T16 (#577): the curator's honest absence is the canonical
            // compact state, not a bare Text.
            EmptyStateRow(
                icon = PaperInkIcons.Bookmark,
                title = stringResource(R.string.curator_profile_empty),
                body = "",
                modifier = Modifier.testTag("curator_profile_empty")
            )
            return@Column
        }
        // #705 — the showcase renders AFTER the honest-absence branch, and that
        // order is the ticket's fourth criterion rather than an accident: no
        // publications means no profile, and a showcase above an empty shelf
        // would be a shelf with nothing behind it. The data already agrees (the
        // showcase rides on the collections), so this makes the rule structural
        // instead of merely implied.
        if (showcase.isNotEmpty()) {
            CuratorShowcase(showcase)
        }
        rows.forEach { row ->
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .clickable { onOpen(row.documentId) }
                    .padding(horizontal = 16.dp, vertical = 8.dp)
                    .testTag("curator_collection_${row.documentId}")
            ) {
                Text(text = row.title, style = MaterialTheme.typography.bodyLarge)
                CollectionRatingLine(average = row.average, ratingCount = row.ratingCount)
            }
        }
    }
}

/** #705 — the curator's chosen awards, by the names published with them. */
@Composable
private fun CuratorShowcase(awards: List<ShowcaseAwardSnapshot>) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .testTag("curator_profile_showcase")
    ) {
        Text(
            text = stringResource(R.string.achievements_showcase),
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier
                .semantics { heading() }
                .testTag("curator_profile_showcase_heading")
        )
        awards.forEach { award ->
            Text(
                text = award.name,
                style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier
                    .padding(vertical = 4.dp)
                    .testTag("curator_profile_award_${award.id}")
            )
        }
    }
}
