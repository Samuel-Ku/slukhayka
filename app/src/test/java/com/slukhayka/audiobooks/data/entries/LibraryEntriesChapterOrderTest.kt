package com.slukhayka.audiobooks.data.entries

import com.slukhayka.audiobooks.data.db.AudiobookDao
import com.slukhayka.audiobooks.data.db.BookmarkEntity
import com.slukhayka.audiobooks.data.db.ChapterEntity
import com.slukhayka.audiobooks.data.db.ChapterOrderRow
import com.slukhayka.audiobooks.data.db.PlaybackProgressEntity
import com.slukhayka.audiobooks.data.imports.ChapterOrder
import com.slukhayka.audiobooks.testing.FakeAudiobookDao
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class LibraryEntriesChapterOrderTest {
    private val progress = PlaybackProgressEntity("edition", "book")
    private val bookmark = BookmarkEntity(bookId = "book", chapterIndex = 0, chapterTitle = "A",
        timestampSeconds = 12, note = "note")
    private val positions = MutableStateFlow(listOf(progress))
    private val bookmarks = MutableStateFlow(listOf(bookmark))
    private val orders = MutableStateFlow<List<ChapterOrderRow>>(emptyList())
    private val entries = LibraryEntries(object : AudiobookDao by FakeAudiobookDao() {
        override fun observeChapterOrderRows() = orders
        override fun getAllPlaybackProgress() = positions
        override fun getAllBookmarks() = bookmarks
    }, emptyList())

    @Test
    fun `order changes reproject both streams and listener edits reuse the latest indices`() = runTest {
        val seen = mutableListOf<PlaybackProgressEntity>()
        val marks = mutableListOf<BookmarkEntity>()
        val listener = entries.recentProgress.onEach { seen.add(it.single()) }.launchIn(backgroundScope)
        val reader = entries.allBookmarks.onEach { marks.add(it.single()) }.launchIn(backgroundScope)
        runCurrent()
        assertEquals(progress, seen.single())
        assertEquals(bookmark, marks.single())

        val memory = ChapterOrder.encode(listOf("A", "B"))
        val reversed = object : AbstractList<ChapterOrderRow>() {
            var reads = 0
            override val size = 2
            override fun get(index: Int): ChapterOrderRow {
                reads++
                val id = listOf("B", "A")[index]
                return ChapterOrderRow(ChapterEntity(id, "book", index, id, 60), memory)
            }
        }
        orders.value = reversed
        runCurrent()
        assertEquals(progress.copy(currentChapterIndex = 1), seen.last())
        assertEquals(bookmark.copy(chapterIndex = 1), marks.last())
        val reads = reversed.reads
        assertTrue(reads > 0)

        positions.value = listOf(progress.copy(currentPositionSeconds = 42))
        bookmarks.value = listOf(bookmark.copy(note = "edited"))
        runCurrent()
        assertEquals(positions.value.single().copy(currentChapterIndex = 1), seen.last())
        assertEquals(bookmarks.value.single().copy(chapterIndex = 1), marks.last())
        assertEquals(reads, reversed.reads)

        orders.value = emptyList()
        runCurrent()
        assertEquals(positions.value.single(), seen.last())
        assertEquals(bookmarks.value.single(), marks.last())

        listener.cancelAndJoin()
        reader.cancelAndJoin()
        assertEquals(0, orders.subscriptionCount.value)
        assertEquals(0, positions.subscriptionCount.value)
        assertEquals(0, bookmarks.subscriptionCount.value)
    }

    @Test
    fun `collectors subscribe independently and a fresh collection preserves unknown indices`() = runTest {
        assertEquals(0, orders.subscriptionCount.value)
        val first = entries.recentProgress.launchIn(backgroundScope)
        val other = entries.recentProgress.launchIn(backgroundScope)
        runCurrent()
        assertEquals(2, orders.subscriptionCount.value)
        first.cancelAndJoin()
        assertEquals(1, orders.subscriptionCount.value)
        other.cancelAndJoin()
        assertEquals(0, orders.subscriptionCount.value)
        positions.value = listOf(progress.copy(currentChapterIndex = 99))
        assertEquals(positions.value, entries.recentProgress.first())
        assertEquals(0, orders.subscriptionCount.value)
    }
}
