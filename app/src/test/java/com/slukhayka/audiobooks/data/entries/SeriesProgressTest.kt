package com.slukhayka.audiobooks.data.entries

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SeriesProgressTest {
    private fun member(id: String, number: Int?, finished: Boolean = false) =
        SeriesProgressMember(id, number, finished)

    @Test
    fun `missing middle part is a gap and arrival closes it without duplicating editions`() {
        val first = listOf(member("one", 1, true), member("three", 3))
        val before = seriesProgress(first)
        assertEquals(listOf(SeriesNumberGap(2, 2)), before.gaps)
        assertEquals(2, before.knownWorks)
        assertEquals(1, before.finishedWorks)
        val after = seriesProgress(first + member("two", 2) + member("two", 2))
        assertTrue(after.gaps.isEmpty())
        assertEquals(setOf(1, 2, 3), after.numberedParts)
        assertEquals(3, after.knownWorks)
    }

    @Test
    fun `finished narration counts once per work and repeated numbers stay unique`() {
        val result = seriesProgress(listOf(member("a", 4), member("a", 4, true), member("b", 4, true)))
        assertEquals(2, result.knownWorks)
        assertEquals(2, result.finishedWorks)
        assertEquals(setOf(4), result.numberedParts)
        assertTrue(result.gaps.isEmpty())
    }

    @Test
    fun `unknown and conflicting positions never invent missing publications`() {
        val result = seriesProgress(listOf(member("", 1, true), member("a", null),
            member("b", 0), member("c", -2), member("d", 2), member("d", 9), member("e", 6)))
        assertEquals(5, result.knownWorks)
        assertEquals(0, result.finishedWorks)
        assertEquals(setOf(6), result.numberedParts)
        assertTrue(result.gaps.isEmpty())
    }

    @Test
    fun `large gap is represented as one bounded range`() {
        val result = seriesProgress(listOf(member("a", 1), member("b", Int.MAX_VALUE)))
        assertEquals(listOf(SeriesNumberGap(2, Int.MAX_VALUE - 1)), result.gaps)
        assertEquals(SeriesProgress(), seriesProgress(emptyList()))
    }
}
