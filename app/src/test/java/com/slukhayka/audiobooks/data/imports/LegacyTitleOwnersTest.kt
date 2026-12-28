package com.slukhayka.audiobooks.data.imports

import com.slukhayka.audiobooks.data.db.BookRow
import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.random.Random

class LegacyTitleOwnersTest {
    private fun book(id: String, title: String) = BookRow(
        id, title, author = "", narrator = "", description = "", coverDrawableRes = 0,
        genre = "", sourceUrl = ""
    )

    private fun lineage(id: String) =
        LocalFolderLineage(id, LocalFolderGrouping.ONE_BOOK, emptySet(), emptyMap())

    @Test fun keepsAmbiguousOwnersButCountsEachIdOnce() {
        val books = listOf("a", "a", "b", "c").map { book(it, "Ліс") }
        val owners = LegacyTitleOwners(books, listOf(lineage("c"), lineage("c")))
        assertEquals(setOf("a", "b"), owners["Ліс"])
        assertEquals(emptySet<String>(), owners["ліс"])
        assertEquals(emptySet<String>(), owners["Ліс "])
        assertEquals(setOf("a"), LegacyTitleOwners(books.take(2), emptyList())["Ліс"])
    }

    @Test fun matchesPreviousScanForEveryTitle() {
        val random = Random(1052)
        val titles = listOf("", "Ліс", "ліс", "Ліс ", "Книга", "Книга 2")
        repeat(200) {
            val books = List(random.nextInt(30)) { book(random.nextInt(15).toString(), titles.random(random)) }
            val memory = List(random.nextInt(20)) { lineage(random.nextInt(20).toString()) }
            val owners = LegacyTitleOwners(books, memory)
            for (title in titles) {
                val expected = books.filter { book ->
                    memory.none { it.bookId == book.id } && book.title == title
                }.map { it.id }.toSet()
                assertEquals(expected, owners[title])
            }
        }
    }

    @Test fun readsBooksOnlyOnFirstFallback() {
        val books = mutableListOf<BookRow>()
        val owners = LegacyTitleOwners(books, emptyList())
        books.add(book("a", "Ліс"))
        assertEquals(setOf("a"), owners["Ліс"])
        books.clear()
        assertEquals(setOf("a"), owners["Ліс"])
    }
}
