package com.slukhayka.audiobooks.ui.library

import com.slukhayka.audiobooks.data.db.AudiobookEntity
import com.slukhayka.audiobooks.data.db.PlaybackProgressEntity
import org.junit.Assert.assertEquals
import org.junit.Test

class LibraryHeaderCountTest {
    private fun entity(id: String, mergeKey: String) = AudiobookEntity(
        id = id,
        title = "Кобзар",
        author = "Тарас Шевченко",
        narrator = "Читець",
        description = "",
        coverDrawableRes = 0,
        genre = "",
        sourceUrl = "local"
    ).apply { this.mergeKey = mergeKey }

    private fun row(id: String, mergeKey: String, total: Long = 100L) = LibraryBook(
        book = entity(id, mergeKey),
        progress = null,
        cumulativePositionSeconds = 0L,
        totalDurationSeconds = total
    )

    @Test
    fun `header counts Works not narrations`() {
        val books = listOf(
            row("a", "k", 100L),
            row("b", "k", 200L),
            row("c", "", 50L)
        )
        assertEquals("two editions of one Work count as one book", 2, libraryHeaderBookCount(books))
        assertEquals("duration counts one primary per Work", 150L, libraryHeaderTotalSeconds(books))
    }

    @Test
    fun `shared header and statistics count keeps unknown Works separate`() {
        val books = listOf(
            row("first-narration", "known-work"),
            row("second-narration", "known-work"),
            row("unknown-a", ""),
            row("unknown-b", ""),
            row("unknown-a", "")
        )

        assertEquals(3, libraryHeaderBookCount(books))
        assertEquals(3, libraryHeaderBookCount(books.reversed()))
        assertEquals(0, libraryHeaderBookCount(emptyList()))
    }

    @Test
    fun `header duration follows the selected narration without counting the Work twice`() {
        val first = row("a", "k", 100L).copy(
            progress = PlaybackProgressEntity(editionId = "edition-a", bookId = "a"),
            cumulativePositionSeconds = 80L
        )
        val second = row("b", "k", 200L).copy(
            progress = PlaybackProgressEntity(editionId = "edition-b", bookId = "b"),
            cumulativePositionSeconds = 20L
        )

        assertEquals(1, libraryHeaderBookCount(listOf(first, second)))
        assertEquals(100L, libraryHeaderTotalSeconds(listOf(first, second)))

        val resumed = listOf(first, second.copy(cumulativePositionSeconds = 180L))
        assertEquals(1, libraryHeaderBookCount(resumed))
        assertEquals(200L, libraryHeaderTotalSeconds(resumed))
    }

}