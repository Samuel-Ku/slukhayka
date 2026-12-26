package com.slukhayka.audiobooks.data.entries

import com.slukhayka.audiobooks.data.db.AudiobookEntity
import com.slukhayka.audiobooks.data.source.SourceRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * #737 — the offline, library-first half of search: owned rows matched by
 * title, author, real narrator, series, genre or description without a request.
 */
class LibrarySearchTest {

    private fun book(id: String, title: String, author: String) = AudiobookEntity(
        id = id,
        title = title,
        author = author,
        narrator = "",
        description = "",
        coverDrawableRes = 0,
        genre = "",
        sourceUrl = ""
    )

    private val library = listOf(
        book("1", "Темна матерія", "Блейк Крауч"),
        book("2", "Кобзар", "Тарас Шевченко"),
        book("3", "1984", "Джордж Орвелл")
    )

    @Test
    fun matchesTitleOrAuthorCaseInsensitively() {
        assertEquals(listOf("1"), library.matchingLibraryQuery("темна").map { it.id })
        assertEquals(listOf("1"), library.matchingLibraryQuery("КРАУЧ").map { it.id })
        assertEquals(listOf("2"), library.matchingLibraryQuery("шевченко").map { it.id })
    }

    @Test
    fun aQueryWithNoLocalHitIsHonestlyEmpty() {
        assertTrue(library.matchingLibraryQuery("Місто").isEmpty())
    }

    @Test
    fun aBlankQueryIsNotASearch_andReturnsTheWholeLibrary() {
        assertEquals(library, library.matchingLibraryQuery("   "))
    }

    @Test
    fun anImportedSourceHitBecomesALocalMatch() {
        val beforeImport = emptyList<AudiobookEntity>()
        assertTrue(beforeImport.matchingLibraryQuery("Боварі").isEmpty())

        // The same shape the import door materializes for a source hit.
        val imported = beforeImport + book("imported", "Пані Боварі", "Гюстав Флобер")

        assertEquals(listOf("imported"), imported.matchingLibraryQuery("Боварі").map { it.id })
        assertEquals(listOf("imported"), imported.matchingLibraryQuery("Флобер").map { it.id })
    }

    @Test
    fun matchesEachAdditionalLocalFieldCaseInsensitivelyAndTrimsTheQuery() {
        val books = listOf(
            book("narrator", "Один", "Автор").copy(narrator = "Наталя Сумська"),
            book("series", "Два", "Автор").apply { seriesTitle = "Дискосвіт" },
            book("genre", "Три", "Автор").copy(genre = "Наукова фантастика"),
            book("description", "Чотири", "Автор").copy(description = "Подорож крізь час")
        )

        assertEquals(listOf("narrator"), books.matchingLibraryQuery("  СУМСЬКА  ").map { it.id })
        assertEquals(listOf("series"), books.matchingLibraryQuery("ДИСКОСВІТ").map { it.id })
        assertEquals(listOf("genre"), books.matchingLibraryQuery("ФАНТАСТИКА").map { it.id })
        assertEquals(listOf("description"), books.matchingLibraryQuery("КРІЗЬ ЧАС").map { it.id })
    }

    @Test
    fun singleCharacterQueriesKeepTitleAndAuthorMatchesWithoutMetadataNoise() {
        val books = listOf(
            book("title", "Нейромант", "Вільям Гібсон"),
            book("author", "Книга", "Назар"),
            book("genre", "1984", "Джордж Орвелл").copy(genre = "Антиутопія"),
            book("narrator", "Оповідь", "Автор").copy(narrator = "Наталя"),
            book("series", "Оповідь", "Автор").apply { seriesTitle = "Небо" },
            book("description", "Оповідь", "Автор").copy(description = "Ніч")
        )

        assertEquals(listOf("title", "author"), books.matchingLibraryQuery("  н  ").map { it.id })
        assertEquals(listOf("title", "genre"), books.matchingLibraryQuery("АН").map { it.id })
        assertEquals(listOf("author", "narrator"), books.matchingLibraryQuery("НА").map { it.id })
        assertEquals(listOf("title", "series"), books.matchingLibraryQuery("НЕ").map { it.id })
        assertEquals(listOf("description"), books.matchingLibraryQuery("НІ").map { it.id })
    }

    @Test
    fun fabricatedSourceNarratorsAreNotSearchablePeople() {
        val books = SourceRegistry.ids().map { sourceId ->
            book(sourceId, "Книжка", "Автор").copy(narrator = "$sourceId narrator")
        }

        assertTrue(books.isNotEmpty())
        assertTrue(books.matchingLibraryQuery("narrator").isEmpty())
        for (sourceId in SourceRegistry.ids()) {
            assertTrue(books.matchingLibraryQuery(sourceId).isEmpty())
        }
        assertEquals(books, books.matchingLibraryQuery("Книжка"))
        assertEquals(books, books.matchingLibraryQuery("Автор"))
    }

    @Test
    fun historical4readNarratorIsNotSearchable() {
        val books = listOf(
            book("legacy", "Книжка", "Автор").copy(narrator = "4read Voice Narrator")
        )

        assertTrue(books.matchingLibraryQuery("Voice").isEmpty())
        assertTrue(books.matchingLibraryQuery("4read").isEmpty())
        assertEquals(books, books.matchingLibraryQuery("Автор"))
    }

    @Test
    fun aRealNameEndingInNarratorRemainsSearchable() {
        val books = listOf(book("real", "Книжка", "Автор").copy(narrator = "Jane narrator"))

        assertEquals(books, books.matchingLibraryQuery("NARRATOR"))
        assertEquals(books, books.matchingLibraryQuery("Jane"))
    }

    @Test
    fun matchingPreservesInputOrderAndDuplicateRows() {
        val first = book("first", "Спільна назва", "Автор").copy(narrator = "Спільний голос")
        val second = book("second", "Інша назва", "Автор").copy(description = "Спільний опис")
        val books = listOf(second, library[0], first, second)

        assertEquals(listOf(second, first, second), books.matchingLibraryQuery("Спільн"))
        assertEquals(books, books.matchingLibraryQuery(""))
    }

}
