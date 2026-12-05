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
}