package com.slukhayka.audiobooks.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.slukhayka.audiobooks.R
import com.slukhayka.audiobooks.data.db.WorkFeedRow
import com.slukhayka.audiobooks.ui.components.BookRow
import com.slukhayka.audiobooks.ui.components.MetadataChip
import com.slukhayka.audiobooks.ui.theme.PaperInkDimens

/**
 * #831 AC-4/AC-5 — the one «Від слухачів» rail on Огляд.
 *
 * Shows works carrying an origin mark from confirmed listener submissions.
 * An empty result hides the whole rail, heading included. The
 * «Only from the shared library» toggle narrows only this rail.
 */
@Composable
fun FromListenersRail(
    rows: List<WorkFeedRow>,
    sharedLibraryOnly: Boolean = false,
    onSharedLibraryOnlyChange: (Boolean) -> Unit = {},
    onOpenRow: (WorkFeedRow) -> Unit = {},
    refusedSourceIds: Set<String> = emptySet(),
    isRefused: (WorkFeedRow) -> Boolean = { false },
    modifier: Modifier = Modifier
) {
    val visibleRows = rows.filter { row ->
        if (isRefused(row) || row.workId in refusedSourceIds) return@filter false
        if (sharedLibraryOnly) row.fromSharedLibrary else true
    }
    if (visibleRows.isEmpty()) return

    Column(modifier = modifier.testTag("from_listeners_rail")) {
        Text(
            text = stringResource(R.string.feed_origin_from_listeners),
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier
                .semantics { heading() }
                .testTag("from_listeners_rail_heading")
        )
        Spacer(Modifier.height(8.dp))
        LazyRow(
            contentPadding = PaddingValues(horizontal = PaperInkDimens.SpacePage),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            items(visibleRows, key = { it.workId }) { row ->
                Column(
                    modifier = Modifier
                        .width(160.dp)
                        .clickable { onOpenRow(row) }
                        .testTag("from_listeners_card_${row.workId}")
                ) {
                    Text(text = row.title, style = MaterialTheme.typography.bodyLarge, maxLines = 2)
                    Spacer(Modifier.height(4.dp))
                    if (row.fromSharedLibrary) {
                        MetadataChip(text = stringResource(R.string.feed_origin_shared_library))
                    } else if (row.fromListeners) {
                        MetadataChip(text = stringResource(R.string.feed_origin_from_listeners))
                    }
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .toggleable(
                    value = sharedLibraryOnly,
                    role = Role.Switch,
                    onValueChange = onSharedLibraryOnlyChange
                )
                .testTag("feed_origin_only_shared")
        ) {
            Text(
                text = stringResource(R.string.feed_origin_only_shared),
                modifier = Modifier.weight(1f)
            )
            Switch(checked = sharedLibraryOnly, onCheckedChange = null)
        }
    }
}

