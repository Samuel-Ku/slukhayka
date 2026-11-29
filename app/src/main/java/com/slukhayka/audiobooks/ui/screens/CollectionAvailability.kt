package com.slukhayka.audiobooks.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.slukhayka.audiobooks.R
import com.slukhayka.audiobooks.ui.icons.PaperInkIcons
import com.slukhayka.audiobooks.ui.icons.PaperInkIconSizes

/** A known local copy is a positive fact; an unknown state has no label. */
@Composable
internal fun CollectionAvailability(availableOffline: Boolean) {
    if (!availableOffline) return
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Icon(PaperInkIcons.Downloaded, contentDescription = null, modifier = Modifier.size(PaperInkIconSizes.Inline),
            tint = MaterialTheme.colorScheme.secondary)
        Text(stringResource(R.string.a11y_available_offline), style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.secondary)
    }
}
