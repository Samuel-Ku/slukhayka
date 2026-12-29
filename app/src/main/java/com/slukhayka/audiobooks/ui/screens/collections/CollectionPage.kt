package com.slukhayka.audiobooks.ui.screens.collections

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics

/**
 * spec-54 T08 (#875) — a collection (or a curator's profile) is a PAGE, not a
 * temporary panel.
 *
 * System Back closes the page. The underlying list stays composed at its scroll position.
 */
@Composable
fun CollectionPage(
    title: String,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    testTag: String = "collection_page",
    content: @Composable () -> Unit
) {
    BackHandler { onClose() }
    Surface(
        modifier = modifier
            .fillMaxSize()
            .testTag(testTag)
            .semantics { paneTitle = title },
        color = MaterialTheme.colorScheme.background
    ) {
        Box(modifier = Modifier.fillMaxSize()) { content() }
    }
}
