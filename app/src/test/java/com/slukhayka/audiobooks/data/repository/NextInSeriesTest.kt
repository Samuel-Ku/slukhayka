package com.slukhayka.audiobooks.data.repository

import com.slukhayka.audiobooks.data.catalog.nextInSeries
import com.slukhayka.audiobooks.testing.TestDataFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Pure-function tests for the "continue the series" resolution (spec-9 T4).
 * The function prefers a volume-number match, falls back to series page order,
 * and hides (null) when there is no next volume.
 */
class NextInSeriesTest {

    private val base = TestDataFactory.dataBooks()

    private fun seriesBook(id: String, seriesIndex: Int?): com.slukhayka.audiobooks.data.db.AudiobookEntity =
        // ADR-0009: series fields are @Ignore projections — set in place.
        base.first().copy(id = id).also {
            it.seriesTitle = "Сага"
            it.seriesUrl = "https://4read.org/xfsearch/cikl/saga/"
            it.seriesIndex = seriesIndex
        }

    private val volumes = listOf(
        seriesBook("book-1", seriesIndex = 1),
        seriesBook("book-2", seriesIndex = 2),
        seriesBook("book-3", seriesIndex = 3)
    )

    @Test
    fun `volume number match returns the next volume`() {
        val next = nextInSeries(currentIndex = 1, currentId = "book-1", seriesBooks = volumes)
        assertEquals("book-2", next?.id)
    }

    @Test
    fun `last volume yields null`() {
        val next = nextInSeries(currentIndex = 3, currentId = "book-3", seriesBooks = volumes)
        assertNull(next)
    }

    @Test
    fun `missing volume numbers fall back to series page order`() {
        val unordered = listOf(
            seriesBook("book-2", seriesIndex = null),
            seriesBook("book-1", seriesIndex = null),
            seriesBook("book-3", seriesIndex = null)
        )
        val next = nextInSeries(currentIndex = null, currentId = "book-1", seriesBooks = unordered)
        assertEquals("book-3", next?.id)
    }

    @Test
    fun `current book not in the list yields null unless an index match exists`() {
        // No volume number to match and the book isn't in the list → nothing to suggest.
        assertNull(nextInSeries(currentIndex = null, currentId = "unknown", seriesBooks = volumes))
        // A volume number that has no following volume, and the book isn't in the list.
        assertNull(nextInSeries(currentIndex = 5, currentId = "unknown", seriesBooks = volumes))
        // The volume number is the source of truth: even when the id is not in
        // the list, volume 1 implies volume 2 is the next.
        assertEquals("book-2", nextInSeries(currentIndex = 1, currentId = "unknown", seriesBooks = volumes)?.id)
    }

    @Test
    fun `empty series list yields null`() {
        assertNull(nextInSeries(currentIndex = 1, currentId = "book-1", seriesBooks = emptyList()))
    }

    @Test
    fun `missing numbered volume is not silently skipped`() {
        val partial = listOf(
            seriesBook("book-1", seriesIndex = 1),
            seriesBook("book-5", seriesIndex = 5)
        )
        // Page order cannot turn volume 5 into the missing volume 2.
        val next = nextInSeries(currentIndex = 1, currentId = "book-1", seriesBooks = partial)
        assertNull(next)
    }

    @Test
    fun `page order does not recommend an earlier or equal numbered volume`() {
        for (index in listOf(1, 2)) {
            val page = listOf(seriesBook("current", 2), seriesBook("other", index))
            assertNull(nextInSeries(2, "current", page))
        }
    }

    @Test
    fun `number match cannot recommend the current book`() {
        val page = listOf(seriesBook("current", 2))
        assertNull(nextInSeries(1, "current", page))
    }

    @Test
    fun `duplicate current entries do not hide the next distinct book`() {
        val page = listOf(
            seriesBook("current", null),
            seriesBook("current", null),
            seriesBook("next", null)
        )
        assertEquals("next", nextInSeries(null, "current", page)?.id)
    }

    @Test
    fun `unknown current number uses the series page number to avoid going backwards`() {
        val page = listOf(seriesBook("current", 3), seriesBook("earlier", 1))
        assertNull(nextInSeries(null, "current", page))
    }

    @Test
    fun `unknown next number preserves page order fallback`() {
        val page = listOf(seriesBook("current", 1), seriesBook("next", null))
        assertEquals("next", nextInSeries(1, "current", page)?.id)
    }

    @Test
    fun `numbered successor wins over an earlier page neighbor`() {
        val page = listOf(
            seriesBook("current", 2),
            seriesBook("earlier", 1),
            seriesBook("next", 3)
        )
        assertEquals("next", nextInSeries(2, "current", page)?.id)
    }
}
