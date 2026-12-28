package com.slukhayka.audiobooks.ui.library

import android.content.Context
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.slukhayka.audiobooks.testing.TestDataFactory
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Persistence tests for [ListenPrefsStore] (wayfinder #62): every control —
 * reorder, hide, restore, dismiss, undismiss — survives a fresh store over
 * the same preferences file, exactly as a process restart would see it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ListenPrefsStoreTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    private fun store() = ListenPrefsStore(context)

    @Test
    fun `defaults are empty order, nothing hidden, nothing dismissed`() {
        val store = store()
        assertTrue(store.order.isEmpty())
        assertTrue(store.hiddenBlockIds.isEmpty())
        assertTrue(store.dismissedBookIds.isEmpty())
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `snapshots follow another store and reread persisted choices on resubscription`() = runTest {
        val reader = store()
        val writer = store()
        val travel = ListenComposer.BlockId.TRAVEL
        val short = ListenComposer.BlockId.SHORT
        val movedOrder = listOf(
            ListenComposer.BlockId.HERO,
            ListenComposer.BlockId.ALMOST_DONE,
            ListenComposer.BlockId.RETURN,
            ListenComposer.BlockId.NEXT_IN_SERIES,
            short,
            travel,
            ListenComposer.BlockId.FAVORITE_AUTHORS,
            ListenComposer.BlockId.RECENTLY_ADDED,
            ListenComposer.BlockId.FINISHED,
        )
        writer.persistOrder(movedOrder)
        writer.hideBlock(travel)
        writer.dismissBook("a")

        val received = mutableListOf<ListenPrefsSnapshot>()
        val subscription = backgroundScope.launch { reader.snapshots.toList(received) }
        runCurrent()
        val first = received.last()
        assertEquals(movedOrder, first.order)
        assertEquals(setOf(travel), first.hiddenBlockIds)
        assertEquals(setOf("a"), first.dismissedBookIds)

        writer.persistOrder(ListenComposer.DEFAULT_ORDER)
        writer.hideBlock(short)
        writer.unhideBlock(travel)
        writer.dismissBook("b")
        writer.dismissBook("c")
        shadowOf(Looper.getMainLooper()).idle()
        runCurrent()
        val latest = received.last()
        assertEquals(ListenComposer.DEFAULT_ORDER, latest.order)
        assertEquals(setOf(short), latest.hiddenBlockIds)
        assertEquals(setOf("a", "b", "c"), latest.dismissedBookIds)
        assertEquals(movedOrder, first.order)
        assertEquals(setOf(travel), first.hiddenBlockIds)
        assertEquals(setOf("a"), first.dismissedBookIds)

        subscription.cancelAndJoin()
        writer.restoreHiddenBlocks()
        writer.undismissBook("a")
        val resumed = mutableListOf<ListenPrefsSnapshot>()
        backgroundScope.launch { reader.snapshots.toList(resumed) }
        runCurrent()
        assertTrue(resumed.last().hiddenBlockIds.isEmpty())
        assertEquals(setOf("b", "c"), resumed.last().dismissedBookIds)
    }

    @Test
    fun `unhide restores ONE block and round-trips through a fresh store`() {
        val store = store()
        store.hideBlock(ListenComposer.BlockId.TRAVEL)
        store.hideBlock(ListenComposer.BlockId.SHORT)
        store.unhideBlock(ListenComposer.BlockId.TRAVEL)
        assertFalse(store.hiddenBlockIds.contains(ListenComposer.BlockId.TRAVEL))
        assertTrue(store.hiddenBlockIds.contains(ListenComposer.BlockId.SHORT))

        // A fresh store over the same prefs file sees the same state — the
        // sheet's per-row show toggle survives a process restart.
        val reloaded = store()
        assertEquals(setOf(ListenComposer.BlockId.SHORT), reloaded.hiddenBlockIds)
    }

    @Test
    fun `hide and restore round-trips through a fresh store`() {
        val store = store()
        store.hideBlock(ListenComposer.BlockId.ALMOST_DONE)
        store.hideBlock(ListenComposer.BlockId.SHORT)
        assertTrue(store.hiddenBlockIds.contains(ListenComposer.BlockId.ALMOST_DONE))

        val reloaded = store()
        assertTrue(reloaded.hiddenBlockIds.contains(ListenComposer.BlockId.SHORT))

        reloaded.restoreHiddenBlocks()
        val afterRestore = store()
        assertTrue(afterRestore.hiddenBlockIds.isEmpty())
    }

    @Test
    fun `dismiss and undismiss round-trips through a fresh store`() {
        val store = store()
        store.dismissBook("book-1")
        store.dismissBook("book-2")
        assertTrue(store.dismissedBookIds.containsAll(listOf("book-1", "book-2")))

        val reloaded = store()
        reloaded.undismissBook("book-1")
        val after = store()
        assertEquals(setOf("book-2"), after.dismissedBookIds)
    }

    @Test
    fun `reorder after dismiss keeps both independent`() {
        val store = store()
        store.dismissBook("book-x")
        store.persistOrder(ListenComposer.DEFAULT_ORDER.reversed())

        val reloaded = store()
        assertTrue(reloaded.dismissedBookIds.contains("book-x"))
        assertFalse(reloaded.dismissedBookIds.contains("book-1"))
        assertEquals(ListenComposer.DEFAULT_ORDER.reversed(), reloaded.order)
    }

    /**
     * #1703 — the UI contract behind the «Повернути» snackbar: undoing a
     * dismissal really puts the Work back on a shelf. `undismissBook` alone
     * only edits the preference set; this walks the same composer the screen
     * runs, so a restored id that no block claims would still fail.
     */
    @Test
    fun `undismiss puts the work back on the shelf`() {
        val store = store()
        val books = buildLibraryBooks(
            books = TestDataFactory.dataBooks(),
            progressList = emptyList(),
            chaptersByBook = emptyMap(),
        )
        // The production copy: the composer's own strings are not under test.
        val copy = ResourceListenCopy(context.resources)
        val bookId = books[1].book.id

        fun onShelf(): Boolean = ListenComposer
            .compose(books, nextInSeries = null, prefs = store, copy = copy)
            .any { block -> block.books.any { it.book.id == bookId } }

        assertTrue("the fixture must start on a shelf", onShelf())

        store.dismissBook(bookId)
        assertFalse("dismiss removes the work from every shelf", onShelf())

        store.undismissBook(bookId)
        assertTrue("undo restores the work to the shelf", onShelf())
    }
}
