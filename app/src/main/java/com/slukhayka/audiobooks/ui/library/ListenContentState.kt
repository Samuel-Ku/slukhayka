package com.slukhayka.audiobooks.ui.library

internal enum class ListenContent {
    /** The first real library value has not arrived: render the header only. */
    Loading,

    /** Read, and genuinely empty: the fresh-install CTAs. */
    FreshInstall,

    /** Read, with at least one visible shelf. */
    Shelves,

    /** Read, the listener hid every block that would otherwise compose. */
    AllShelvesHidden,

    /** Read, no shelf composes for this library yet — not the listener's choice. */
    NoMatchingShelves,
}

internal fun listenContentFor(
    libraryLoaded: Boolean,
    blocksReady: Boolean,
    allBooksEmpty: Boolean,
    composedBlocks: Int,
    dedupedBlocks: Int,
    hiddenBlockCount: Int,
): ListenContent = when {
    // Cold start is NOT an empty library — the #1704 false flash.
    !libraryLoaded || !blocksReady -> ListenContent.Loading
    allBooksEmpty -> ListenContent.FreshInstall
    // After the first real composition zero visible blocks is legitimate, but
    // "all shelves hidden" needs a composed shelf the listener can restore.
    // Persisted hidden ids for shelves that no longer compose leave the
    // management sheet with no row, so that is the honest "no matching shelf"
    // state, not a choice the screen can undo (#1858, ADR-0014).
    composedBlocks == 0 || dedupedBlocks == 0 ->
        if (composedBlocks > 0 && hiddenBlockCount > 0) {
            ListenContent.AllShelvesHidden
        } else {
            ListenContent.NoMatchingShelves
        }
    else -> ListenContent.Shelves
}
