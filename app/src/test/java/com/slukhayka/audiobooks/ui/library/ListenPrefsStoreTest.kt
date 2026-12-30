package com.slukhayka.audiobooks.ui.library

import android.content.Context
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.slukhayka.audiobooks.testing.TestDataFactory
import com.slukhayka.audiobooks.ui.library.ListenComposer.BlockId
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
@Config(application = android.app.Application::class, sdk = [36])
class ListenPrefsStoreTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    private fun store() = ListenPrefsStore(context)

    /**
     * Writes the raw persisted shelf order — the exact shape a prefs file left
     * by an older app version has. [ListenPrefsStore] owns the key privately
     * and exposes no way to seed a partial order, so the test speaks the
     * stored format directly (one [ListenComposer.BlockId.name] per position).
     */
    private fun seedSavedOrder(order: List<ListenComposer.BlockId>) {
        context.getSharedPreferences("listen_prefs", Context.MODE_PRIVATE)
            .edit()
            .putString("block_order", order.joinToString(",") { it.name })
            .commit()
    }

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
        writer.swapAdjacent(ListenComposer.DEFAULT_ORDER, travel, short)
        writer.hideBlock(travel)
        writer.dismissBook("a")

        val received = mutableListOf<ListenPrefsSnapshot>()
        val subscription = backgroundScope.launch { reader.snapshots.toList(received) }
        runCurrent()
        val first = received.last()
        assertEquals(movedOrder, first.order)
        assertEquals(setOf(travel), first.hiddenBlockIds)
        assertEquals(setOf("a"), first.dismissedBookIds)

        writer.swapAdjacent(movedOrder, short, travel)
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
    fun `moving a block up persists the new order`() {
        val store = store()
        store.swapAdjacent(ListenComposer.DEFAULT_ORDER, BlockId.NEXT_IN_SERIES, BlockId.TRAVEL)
        // Default order is HERO, ALMOST_DONE, RETURN, NEXT_IN_SERIES, TRAVEL…;
        // one move-up puts TRAVEL one step higher (position 3, 0-based).
        assertEquals(3, store.order.indexOf(ListenComposer.BlockId.TRAVEL))
        // The whole default order is materialised once a move writes it, so this
        // count tracks DEFAULT_ORDER — #1469 appended FINISHED (8 → 9).
        assertEquals(ListenComposer.DEFAULT_ORDER.size, store.order.size)

        // A fresh store over the same prefs file sees the same order.
        val reloaded = store()
        assertEquals(store.order, reloaded.order)
    }

    @Test
    fun `moving the first block up is a no-op that leaves the default order`() {
        val store = store()
        store.swapAdjacent(ListenComposer.DEFAULT_ORDER, BlockId.ALMOST_DONE, BlockId.HERO)
        // Nothing was written — an empty persisted order means default priority.
        assertTrue(store.order.isEmpty())
        assertEquals(ListenComposer.DEFAULT_ORDER, ListenComposer.effectiveOrder(store.order))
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
        store.swapAdjacent(ListenComposer.DEFAULT_ORDER, BlockId.HERO, BlockId.ALMOST_DONE)
        assertTrue(store.order.isEmpty())
        store.swapAdjacent(ListenComposer.DEFAULT_ORDER, BlockId.ALMOST_DONE, BlockId.RETURN)

        val reloaded = store()
        assertTrue(reloaded.dismissedBookIds.contains("book-x"))
        assertFalse(reloaded.dismissedBookIds.contains("book-1"))
        assertEquals(listOf(BlockId.HERO, BlockId.RETURN, BlockId.ALMOST_DONE), reloaded.order.take(3))
    }

    /**
     * #1856 — a prefs file saved before the «Прослухані» shelf shipped names
     * only the eight older ids, while the sheet displays it after them.
     * Moving it up must work on that displayed order, not on the raw partial
     * list where `indexOf` answers -1, and the write must save every id so a
     * later successful move cannot keep re-saving the incomplete order.
     */
    @Test
    fun `a shelf missing from the saved order moves up and the full order persists`() {
        val legacyOrder = ListenComposer.DEFAULT_ORDER - ListenComposer.BlockId.FINISHED
        seedSavedOrder(legacyOrder)
        val store = store()
        assertEquals(legacyOrder, store.order)

        store.swapAdjacent(ListenComposer.DEFAULT_ORDER, BlockId.RECENTLY_ADDED, BlockId.FINISHED)

        val movedOrder = store.order
        assertEquals(
            "«Прослухані» moves one position up from the appended slot",
            legacyOrder.lastIndex,
            movedOrder.indexOf(ListenComposer.BlockId.FINISHED),
        )
        assertEquals(ListenComposer.BlockId.RECENTLY_ADDED, movedOrder.last())
        assertEquals(
            "the write holds every shelf id, without duplicates",
            ListenComposer.DEFAULT_ORDER.size,
            movedOrder.size,
        )
        assertEquals(ListenComposer.DEFAULT_ORDER.toSet(), movedOrder.toSet())
        assertEquals("the move survives a process restart", movedOrder, store().order)
    }

    /**
     * #1856, the other direction: ↓ on the last shelf of the raw saved order
     * used to return early (`index >= current.lastIndex`) because the raw list
     * ends there — even though the sheet shows the appended shelf below it.
     */
    @Test
    fun `the last shelf of a partial saved order moves down below the appended shelf`() {
        val legacyOrder = ListenComposer.DEFAULT_ORDER - ListenComposer.BlockId.FINISHED
        seedSavedOrder(legacyOrder)
        val store = store()

        store.swapAdjacent(listOf(BlockId.RECENTLY_ADDED, BlockId.FINISHED), BlockId.RECENTLY_ADDED, BlockId.FINISHED)

        val movedOrder = store.order
        assertEquals(
            "the appended shelf is now above the moved one",
            legacyOrder.lastIndex,
            movedOrder.indexOf(ListenComposer.BlockId.FINISHED),
        )
        assertEquals(ListenComposer.BlockId.RECENTLY_ADDED, movedOrder.last())
        assertEquals(
            "the write holds every shelf id, without duplicates",
            ListenComposer.DEFAULT_ORDER.size,
            movedOrder.size,
        )
        assertEquals(ListenComposer.DEFAULT_ORDER.toSet(), movedOrder.toSet())
        assertEquals("the move survives a process restart", movedOrder, store().order)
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

    @Test
    fun `the first visible shelf claims a shared book while both shelves stay in management`() {
        val store = store()
        val book = TestDataFactory.dataBooks().first().copy(isDownloaded = true, totalDurationSeconds = 3600L)
        book.isFavorite = false
        book.createdAt = TestDataFactory.FIXED_CLOCK_MS
        val now = book.createdAt + 30L * 24 * 3600 * 1000
        val library = buildLibraryBooks(listOf(book), progressList = emptyList(), chaptersByBook = emptyMap())
        val copy = ResourceListenCopy(context.resources)
        val travel = ListenComposer.BlockId.TRAVEL
        val short = ListenComposer.BlockId.SHORT
        val travelFirst = listOf(travel, short)
        val shortFirst = listOf(short, travel)

        fun assertShelves(managed: List<ListenComposer.BlockId>, vararg displayed: ListenComposer.BlockId) {
            val blocks = ListenComposer.compose(library, nextInSeries = null, prefs = store, now = now, copy = copy)
            val visible = blocks.filter { it.id !in store.hiddenBlockIds }
            val rows = deduplicateListenShelves(visible).filter { it.books.isNotEmpty() }
            fun contents(blocks: List<ListenComposer.Block>) =
                blocks.map { block -> block.id to block.books.map { it.book.id } }

            assertEquals(managed.map { it to listOf(book.id) }, contents(blocks))
            assertEquals(displayed.map { it to listOf(book.id) }, contents(rows))
        }

        assertShelves(travelFirst, travel)
        store.hideBlock(travel)
        assertShelves(travelFirst, short)
        store.unhideBlock(travel)
        assertShelves(travelFirst, travel)

        store.swapAdjacent(travelFirst, travel, short)
        assertShelves(shortFirst, short)
        store.hideBlock(short)
        assertShelves(shortFirst, travel)
        store.hideBlock(travel)
        assertShelves(shortFirst)
        assertEquals(setOf(short, travel), store.hiddenBlockIds)

        store.restoreHiddenBlocks()
        assertShelves(shortFirst, short)
        assertTrue(store.hiddenBlockIds.isEmpty())
    }
}
