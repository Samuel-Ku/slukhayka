package com.slukhayka.audiobooks.ui

import com.slukhayka.audiobooks.data.db.ChapterEntity
import com.slukhayka.audiobooks.data.db.PlaybackProgressEntity
import com.slukhayka.audiobooks.ui.screens.bookDetailBookmarkPosition
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BookDetailBookmarkPositionTest {
    private val chapters = listOf(
        ChapterEntity("b-one", "b", 0, "One", 100),
        ChapterEntity("b-two", "b", 1, "Two", 100)
    )
    private val saved = PlaybackProgressEntity("edition-b", "b", 1, 37L)

    @Test
    fun `another book in player uses opened book saved chapter and time`() {
        val result = bookDetailBookmarkPosition("b", chapters, "a", 0, 2_400_000L, saved)!!
        assertEquals(1, result.chapterIndex)
        assertEquals("b-two", result.chapter.id)
        assertEquals("Two", result.chapter.title)
        assertEquals(37L, result.timestampSeconds)
    }

    @Test
    fun `empty player without saved state offers no invented position`() {
        assertNull(bookDetailBookmarkPosition("b", chapters, null, 0, 0L, null))
        assertNull(bookDetailBookmarkPosition("b", chapters, "a", 0, 2_400_000L, null))
    }

    @Test
    fun `matching paused player uses live position ahead of saved state`() {
        val result = bookDetailBookmarkPosition("b", chapters, "b", 0, 42_900L, saved)!!
        assertEquals("b-one", result.chapter.id)
        assertEquals(42L, result.timestampSeconds)
    }

    @Test
    fun `empty player uses an actual saved zero position`() {
        val result = bookDetailBookmarkPosition("b", chapters, null, 0, 0L,
            saved.copy(currentChapterIndex = 0, currentPositionSeconds = 0L))!!
        assertEquals("b-one", result.chapter.id)
        assertEquals(0L, result.timestampSeconds)
    }

    @Test
    fun `missing chapter or unrelated saved state cannot produce bookmark`() {
        assertNull(bookDetailBookmarkPosition("b", chapters, null, 0, 0L, saved.copy(bookId = "a")))
        assertNull(bookDetailBookmarkPosition("b", chapters, "b", 4, 42_000L, saved))
        assertNull(bookDetailBookmarkPosition("b", emptyList(), null, 0, 0L, saved))
    }
}
