package com.slukhayka.audiobooks.data.achievements

import com.slukhayka.audiobooks.data.universe.UniverseList
import com.slukhayka.audiobooks.data.universe.UniverseMatcher
import com.slukhayka.audiobooks.data.universe.UniverseSeries
import org.junit.Assert.assertEquals
import org.junit.Test

class UniverseBreadthTest {
    private val first = UniverseList("a", "A", listOf(
        UniverseSeries("One", aliases = listOf("Shared", ""), urls = listOf("A/")),
        UniverseSeries("Shared", urls = listOf("a"))
    ))
    private val second = UniverseList("b", "B", listOf(
        UniverseSeries("Two", aliases = listOf("shared"), urls = listOf("B/", "a"))
    ))

    @Test fun indexAgreesWithSingleLookupIncludingPositionAndCollisions() {
        for (lists in listOf(listOf(first, second), listOf(second, first))) {
            val index = UniverseMatcher.Index(lists)
            for (title in listOf("", "ONE", "shared", "Two", "unknown")) {
                for (url in listOf(null, " ", " a/", "B", "unknown")) {
                    assertEquals(UniverseMatcher.resolve(lists, title, url), index.resolve(title, url))
                }
            }
        }
    }

    @Test fun countsEachWorkOncePerUniverseAndReadsTheCurrentSnapshot() {
        val books = listOf(
            book("x", "One"), book("x", "Shared"), book("x", null, "b"),
            book("y", "One", "B/"), book("z", null), book("w", "Two", "missing")
        )
        assertEquals(3L, UniverseBreadth.largest(books, listOf(first, second)))
        assertEquals(1L, UniverseBreadth.largest(books.take(2), listOf(first)))
        assertEquals(1L, UniverseBreadth.largest(listOf(book("z", null)), listOf(first)))
        assertEquals(0L, UniverseBreadth.largest(listOf(book("z", null)), listOf(second)))
    }

    private fun book(work: String, title: String?, url: String? = null) =
        OwnLibraryBook("$work-$title", work, "", "", title, url, null, null)
}
