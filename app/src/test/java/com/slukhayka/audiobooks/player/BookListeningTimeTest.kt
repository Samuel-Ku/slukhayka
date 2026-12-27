package com.slukhayka.audiobooks.player

import com.slukhayka.audiobooks.data.db.ChapterEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BookListeningTimeTest {
    private fun chapters(vararg durations: Long) = durations.mapIndexed { index, duration ->
        ChapterEntity(id = "c$index", bookId = "book", chapterIndex = index,
            title = "Chapter $index", durationSeconds = duration)
    }

    @Test
    fun `sixty minutes remaining becomes thirty minutes at double speed`() {
        val time = calculateBookListeningTime(chapters(1800, 3600), currentChapterIndex = 1,
            playbackSpeed = 2f)
        assertEquals(2700L, time.totalSeconds)
        assertEquals(1800L, time.remainingSeconds)
        assertFalse(time.hasUnknownChapterDurations)
    }

    @Test
    fun `unknown chapter never becomes zero in whole book time`() {
        val time = calculateBookListeningTime(chapters(600, 0), currentPositionMs = 300_000)
        assertNull(time.totalSeconds)
        assertNull(time.remainingSeconds)
        assertTrue(time.hasUnknownChapterDurations)
    }

    @Test
    fun `authoritative total does not invent time in unknown preceding chapters`() {
        val time = calculateBookListeningTime(chapters(0, 600, 0), currentChapterIndex = 1,
            bookTotalDurationSeconds = 3600, playbackSpeed = 2f)
        assertEquals(1800L, time.totalSeconds)
        assertNull(time.remainingSeconds)
        assertTrue(time.hasUnknownChapterDurations)
    }

    @Test
    fun `authoritative total and measured prefix determine remaining despite unknown later chapters`() {
        val time = calculateBookListeningTime(chapters(600, 0), currentChapterIndex = 1,
            currentPositionMs = 600_000, bookTotalDurationSeconds = 4800, playbackSpeed = 2f)
        assertEquals(2400L, time.totalSeconds)
        assertEquals(1800L, time.remainingSeconds)
        assertTrue(time.hasUnknownChapterDurations)
    }

    @Test
    fun `known suffix gives remaining even when earlier chapter and total are unknown`() {
        val time = calculateBookListeningTime(chapters(0, 1200, 2400), currentChapterIndex = 1,
            currentPositionMs = 600_000, playbackSpeed = 2f)
        assertNull(time.totalSeconds)
        assertEquals(1500L, time.remainingSeconds)
        assertTrue(time.hasUnknownChapterDurations)
    }

    @Test
    fun `live current chapter measurement completes the duration facts`() {
        val time = calculateBookListeningTime(chapters(600, 0), currentChapterIndex = 1,
            currentPositionMs = 300_000, currentChapterDurationMs = 1200_000)
        assertEquals(1800L, time.totalSeconds)
        assertEquals(900L, time.remainingSeconds)
        assertFalse(time.hasUnknownChapterDurations)
    }

    @Test
    fun `missing chapters make a measured partial list incomplete`() {
        val time = calculateBookListeningTime(chapters(600), expectedChapterCount = 2)
        assertNull(time.totalSeconds)
        assertNull(time.remainingSeconds)
        assertTrue(time.hasUnknownChapterDurations)
    }

    @Test
    fun `position is clamped and invalid speed falls back to normal`() {
        assertEquals(600L, calculateBookListeningTime(chapters(600),
            currentPositionMs = -1000, playbackSpeed = Float.NaN).remainingSeconds)
        assertEquals(0L, calculateBookListeningTime(chapters(600),
            currentPositionMs = 900_000, playbackSpeed = 0f).remainingSeconds)
    }

    @Test
    fun `slower playback increases the whole book and remaining time`() {
        val time = calculateBookListeningTime(chapters(600, 1200), currentChapterIndex = 1,
            currentPositionMs = 300_000, playbackSpeed = 0.5f)
        assertEquals(3600L, time.totalSeconds)
        assertEquals(1800L, time.remainingSeconds)
    }

    @Test
    fun `an absent chapter list keeps its unknown status even with a book total`() {
        val unknown = calculateBookListeningTime(emptyList())
        assertNull(unknown.totalSeconds)
        assertNull(unknown.remainingSeconds)
        assertTrue(unknown.hasUnknownChapterDurations)
        val known = calculateBookListeningTime(emptyList(), bookTotalDurationSeconds = 3600,
            playbackSpeed = 2f, expectedChapterCount = 4)
        assertEquals(1800L, known.totalSeconds)
        assertEquals(1800L, known.remainingSeconds)
        assertTrue(known.hasUnknownChapterDurations)
    }

    @Test
    fun `fractions of remaining seconds round up instead of ending early`() {
        assertEquals(1L, calculateBookListeningTime(chapters(1),
            currentPositionMs = 500, playbackSpeed = 2f).remainingSeconds)
    }
}
