package com.slukhayka.audiobooks.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.slukhayka.audiobooks.data.db.WorkFeedRow
import com.slukhayka.audiobooks.ui.screens.FromListenersRail as ScreenFromListenersRail

@Composable
fun FromListenersRail(
    rows: List<WorkFeedRow>,
    sharedLibraryOnly: Boolean = false,
    onSharedLibraryOnlyChange: (Boolean) -> Unit = {},
    onOpenRow: (WorkFeedRow) -> Unit = {},
    refusedSourceIds: Set<String> = emptySet(),
    isRefused: (WorkFeedRow) -> Boolean = { false },
    modifier: Modifier = Modifier
) = ScreenFromListenersRail(
    rows = rows,
    sharedLibraryOnly = sharedLibraryOnly,
    onSharedLibraryOnlyChange = onSharedLibraryOnlyChange,
    onOpenRow = onOpenRow,
    refusedSourceIds = refusedSourceIds,
    isRefused = isRefused,
    modifier = modifier
)