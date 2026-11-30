package com.slukhayka.audiobooks.ui.screens

import com.slukhayka.audiobooks.ui.library.ListenContent
import com.slukhayka.audiobooks.ui.library.listenContentFor
import org.junit.Assert.assertEquals
import org.junit.Test

class ListenColdStartEmptyStateTest {

    @Test
    fun `cold start is loading, never the fresh-install empty state`() {
        assertEquals(
            "the initial (unloaded) pair must not claim an empty library",
            ListenContent.Loading,
            listenContentFor(
                libraryLoaded = false,
                blocksReady = false,
                allBooksEmpty = true,
                composedBlocks = 0,
                dedupedBlocks = 0,
                hiddenBlockCount = 0,
            ),
        )
    }

    @Test
    fun `a library with books never flashes fresh install while loading`() {
        assertEquals(
            ListenContent.Loading,
            listenContentFor(
                libraryLoaded = false,
                blocksReady = false,
                allBooksEmpty = false,
                composedBlocks = 0,
                dedupedBlocks = 0,
                hiddenBlockCount = 0,
            ),
        )
    }

    @Test
    fun `the empty library is claimed only after the read`() {
        assertEquals(
            ListenContent.FreshInstall,
            listenContentFor(
                libraryLoaded = true,
                blocksReady = true,
                allBooksEmpty = true,
                composedBlocks = 0,
                dedupedBlocks = 0,
                hiddenBlockCount = 0,
            ),
        )
    }

    @Test
    fun `uncomposed blocks are not read as all shelves hidden`() {
        assertEquals(
            "listenBlocks has not published yet; that is loading, not a choice",
            ListenContent.Loading,
            listenContentFor(
                libraryLoaded = true,
                blocksReady = false,
                allBooksEmpty = false,
                composedBlocks = 0,
                dedupedBlocks = 0,
                hiddenBlockCount = 0,
            ),
        )
    }

    @Test
    fun `a ready composer with zero blocks is no matching shelves, not loading`() {
        assertEquals(
            "no eligible book is not the same as the listener hiding shelves",
            ListenContent.NoMatchingShelves,
            listenContentFor(
                libraryLoaded = true,
                blocksReady = true,
                allBooksEmpty = false,
                composedBlocks = 0,
                dedupedBlocks = 0,
                hiddenBlockCount = 0,
            ),
        )
    }

    @Test
    fun `persisted hidden ids without a composed shelf are no matching shelves`() {
        assertEquals(
            "the sheet has no composed row to restore; that is not a hidden choice",
            ListenContent.NoMatchingShelves,
            listenContentFor(
                libraryLoaded = true,
                blocksReady = true,
                allBooksEmpty = false,
                composedBlocks = 0,
                dedupedBlocks = 0,
                hiddenBlockCount = 3,
            ),
        )
    }

    @Test
    fun `all shelves hidden needs hidden ids, not just an empty composer`() {
        assertEquals(
            ListenContent.AllShelvesHidden,
            listenContentFor(
                libraryLoaded = true,
                blocksReady = true,
                allBooksEmpty = false,
                composedBlocks = 9,
                dedupedBlocks = 0,
                hiddenBlockCount = 9,
            ),
        )
        assertEquals(
            ListenContent.NoMatchingShelves,
            listenContentFor(
                libraryLoaded = true,
                blocksReady = true,
                allBooksEmpty = false,
                composedBlocks = 9,
                dedupedBlocks = 0,
                hiddenBlockCount = 0,
            ),
        )
        assertEquals(
            ListenContent.Shelves,
            listenContentFor(
                libraryLoaded = true,
                blocksReady = true,
                allBooksEmpty = false,
                composedBlocks = 9,
                dedupedBlocks = 2,
                hiddenBlockCount = 0,
            ),
        )
    }
}
