package com.slukhayka.audiobooks.ui.library

import com.slukhayka.audiobooks.data.db.AudiobookEntity
import com.slukhayka.audiobooks.data.db.PlaybackProgressEntity
import com.slukhayka.audiobooks.data.duration.DurationBuckets
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LibraryHeaderCountTest {
    private fun entity(id: String, mergeKey: String) = AudiobookEntity(
        id = id,
        title = "Кобзар",
        author = "Тарас Шевченко",
        narrator = "Читець $id",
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
        val totals = LibraryTotals(books)
        assertEquals("two Editions and a keyless import", 2, totals.bookCount)
        assertEquals(LibraryDuration(150L, isLowerBound = false), totals.duration)

        val search = projectLibraryBooks(
            books, LibraryFilter.ALL, LibrarySort.TITLE, "Читець b", gridMode = false, denseTitle = "Пошук"
        )
        assertEquals("search can choose a different primary", "b", search.shownBooks.single().book.id)
        assertNull(search.remainingDuration)
    }

    @Test
    fun `unknown primaries count as Works but only known durations contribute to the lower bound`() {
        val known = row("a", "k", 7_200L)
        val unknownSibling = row("b", "k", 0L)
        val unknown = row("c", "", 0L)
        assertEquals(LibraryDuration(7_200L, false), LibraryTotals(listOf(known, unknownSibling)).duration)
        val mixed = LibraryTotals(listOf(unknownSibling, known, unknown))
        assertEquals(2, mixed.bookCount)
        assertEquals(LibraryDuration(7_200L, true), mixed.duration)
        val legacy = row("d", "", DurationBuckets.FABRICATED_LEGACY_SECONDS)
        assertEquals(LibraryDuration(7_200L, true), LibraryTotals(listOf(known, legacy)).duration)
        assertNull(LibraryTotals(listOf(unknown, legacy)).duration)
        assertNull(LibraryTotals(emptyList()).duration)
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

        assertEquals(3, LibraryTotals(books).bookCount)
        assertEquals(3, LibraryTotals(books.reversed()).bookCount)
        assertEquals(0, LibraryTotals(emptyList()).bookCount)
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

        assertEquals(1, LibraryTotals(listOf(first, second)).bookCount)
        assertEquals(100L, LibraryTotals(listOf(first, second)).duration?.seconds)

        val resumed = listOf(first, second.copy(cumulativePositionSeconds = 180L))
        assertEquals(1, LibraryTotals(resumed).bookCount)
        assertEquals(200L, LibraryTotals(resumed).duration?.seconds)
    }

}
