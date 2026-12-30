package com.slukhayka.audiobooks.data.entries

import com.slukhayka.audiobooks.data.db.AudiobookEntity
import com.slukhayka.audiobooks.data.source.SourceRegistry
import com.slukhayka.audiobooks.ui.library.LibraryBook
import com.slukhayka.audiobooks.ui.library.LibraryFilter
import com.slukhayka.audiobooks.ui.library.LibrarySort
import com.slukhayka.audiobooks.ui.library.filterAndSortLibrary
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
    fun firstDescriptionComparisonAndReplacementUseTheCurrentText() {
        val original = book("same", "Твір", "Автор").copy(description = "х".repeat(1021) + "ВІ!")
        val replacement = original.copy(description = "х".repeat(1021) + "КИ!")
        val cache = LibrarySearchCache()
        assertEquals(listOf(original), listOf(original).matchingLibraryQuery("ві!", cache))
        assertTrue(listOf(original).matchingLibraryQuery("ки!", cache).isEmpty())
        assertEquals(listOf(replacement), listOf(replacement).matchingLibraryQuery("ки!", cache))
        assertTrue(listOf(replacement).matchingLibraryQuery("ві!", cache).isEmpty())
        assertEquals(listOf(original), listOf(original).matchingLibraryQuery("ві!", cache))
    }

    @Test
    fun cachedLiteralDescriptionKeepsCasePunctuationAndTheFullTail() {
        val cache = LibrarySearchCache()
        val rows = listOf("ОСІНЬ.İςſ", "𐐀 КИЇВ", "я".repeat(1500) + " СЛІД!").mapIndexed { i, description ->
            book(i.toString(), "Твір", "Автор").copy(description = description)
        }
        assertTrue(rows.matchingLibraryQuery("невідомий", cache).isEmpty())
        for (q in listOf("ь.", ".i", "Σs", "𐐨 ", "ЇВ", "д!", "л!", "я с")) {
            val expected = rows.filter { it.description.contains(q.trim(), ignoreCase = true) }
            assertEquals(q, expected, rows.matchingLibraryQuery(q, cache))
        }
    }

    @Test
    fun cachedSearchTracksMutableSeriesAndReplacementRowsWithTheSameId() {
        val cache = LibrarySearchCache()
        val row = book("1", "Осінь", "Автор").apply { seriesTitle = "Відьмак"; seriesIndex = 27 }
        val rows = listOf(row)
        assertEquals(rows, rows.matchingLibraryQuery("vidmak 27", cache))
        row.seriesIndex = 29
        assertTrue(rows.matchingLibraryQuery("vidmak 27", cache).isEmpty())
        assertEquals(rows, rows.matchingLibraryQuery("vidmak 29", cache))
        row.seriesTitle = "Мандрівка"
        assertTrue(rows.matchingLibraryQuery("vidmak 29", cache).isEmpty())
        val replacement = row.copy(title = "Кобзар")
        assertEquals(listOf(replacement), listOf(row, replacement).matchingLibraryQuery("kobzar", cache))
    }

    @Test
    fun typingAndErasingKeepTheSameEditionsAndRanksOnBothScreens() {
        val cache = LibrarySearchCache()
        val title = book("1", "Відьмак", "Один")
        val rows = listOf(
            book("2", "Зима", "Відьмак"),
            book("3", "Весна", "Два").copy(description = "х ".repeat(270) + "Відьмак"),
            book("4", "Літо", "Три").copy(narrator = "Відьмак"),
            title, title, book("5", "Осінь", "Чотири").copy(genre = "Відьмак")
        )
        val items = rows.map { LibraryBook(it, null, 0L, 0L, false) }
        for (q in listOf("", "в", "ві", "відь", "відьмок", "відьмак", "vidmak", "dslmvfr", "відь", "в", "")) {
            assertEquals(q, rows.matchingLibraryQuery(q), rows.matchingLibraryQuery(q, cache))
            assertEquals(q, filterAndSortLibrary(items, LibraryFilter.ALL, LibrarySort.TITLE, q),
                filterAndSortLibrary(items, LibraryFilter.ALL, LibrarySort.TITLE, q, cache))
        }
    }

    @Test
    fun parenthesizedOwnedTitleRetainsCorrectedAndTransliteratedWordsOnBothSurfaces() {
        val target = book("parenthetical", "Мандрівка (Додаток 27)", "Орися Лугова")
        val rows = listOf(book("noise", "Зимова долина", "Данило Степовий"), target)
        val libraryRows = rows.map { LibraryBook(it, null, 0L, 0L, false) }
        val queries = listOf(
            "Мандрівка (Додаток 27)",
            "Мандрівка Додаток 27",
            "Мандрівка (Додток 27)",
            "mandrivka (dodatok 27)",
            "mandrivka dodatok 27",
            "Додаток 27"
        )
        for (query in queries) {
            assertEquals("owned: $query", listOf(target.id), rows.matchingLibraryQuery(query).map { it.id })
            assertEquals("library: $query", listOf(target.id),
                filterAndSortLibrary(libraryRows, LibraryFilter.ALL, LibrarySort.TITLE, query).map { it.book.id })
        }
        for (query in listOf("Мандрівка (Додаток 28)", "mandrivka (dodatok 270)",
            "Мандрівка (Подарунок 27)")) {
            assertTrue("owned must verify every word and exact number: $query", rows.matchingLibraryQuery(query).isEmpty())
            assertTrue("library must verify every word and exact number: $query",
                filterAndSortLibrary(libraryRows, LibraryFilter.ALL, LibrarySort.TITLE, query).isEmpty())
        }
    }

    @Test
    fun `corrected title precedes corrected series regardless of library order`() {
        val books = listOf(
            book("series", "Північ", "Автор").apply { seriesTitle = "Мандрівка" },
            book("title", "Мандрівка", "Інший автор")
        )
        assertEquals(listOf("title", "series"), books.matchingLibraryQuery("Мандрывка").map { it.id })
    }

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

        assertEquals(listOf(first, second, second), books.matchingLibraryQuery("Спільн"))
        assertEquals(books, books.matchingLibraryQuery(""))
    }

    @Test
    fun matchesTransliteratedTitlesAndAuthorsWithTheCatalogRules() {
        assertEquals(listOf("2"), library.matchingLibraryQuery("kobzar").map { it.id })
        assertEquals(listOf("2"), library.matchingLibraryQuery("shevchenko").map { it.id })
        assertEquals(listOf("1"), library.matchingLibraryQuery("temna materiia").map { it.id })
    }

    @Test
    fun matchesOneTypoButDoesNotTurnEveryShortInputIntoAFuzzyQuery() {
        assertEquals(listOf("2"), library.matchingLibraryQuery("Кобзра").map { it.id })
        assertEquals(listOf("2"), library.matchingLibraryQuery("Шевченкоо").map { it.id })
        assertTrue(library.matchingLibraryQuery("Кбзр").isEmpty())
        assertTrue(library.matchingLibraryQuery("Кб").isEmpty())
        assertTrue(library.matchingLibraryQuery("Кобзра Шевченкоо").isEmpty())
    }

    @Test
    fun additionalFieldsSupportTheSameTransliterationAndTypoMatching() {
        val books = listOf(
            book("narrator", "Один", "Автор").copy(narrator = "Наталя Сумська"),
            book("series", "Два", "Автор").apply { seriesTitle = "Дискосвіт" },
            book("genre", "Три", "Автор").copy(genre = "Фантастика"),
            book("description", "Чотири", "Автор").copy(description = "Подорож крізь час")
        )

        for ((query, id) in listOf(
            "sumska" to "narrator", "Сумьска" to "narrator",
            "dyskosvit" to "series", "Дискосвті" to "series",
            "fantastyka" to "genre", "Фантасткка" to "genre",
            "podorozh" to "description", "Подоржо" to "description"
        )) {
            assertEquals(query, listOf(id), books.matchingLibraryQuery(query).map { it.id })
        }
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
    fun fuzzyMatchesKeepOrderDuplicatesAndExcludeSourceNarrators() {
        val owned = book("owned", "Кобзар", "Тарас Шевченко")
        val placeholder = book("placeholder", "Інша книга", "Автор").copy(
            narrator = "4read Voice Narrator"
        )
        val books = listOf(owned, placeholder, owned)

        assertEquals(listOf(owned, owned), books.matchingLibraryQuery("Кобзра"))
        assertTrue(books.matchingLibraryQuery("narratro").isEmpty())
        assertTrue(books.matchingLibraryQuery("voiec").isEmpty())
    }

    @Test
    fun literalSubstringsAndPunctuationRemainSearchable() {
        val owned = book("literal", "Темна матерія (1984)", "Автор").copy(
            description = "Позначка: [особлива]"
        )
        val books = listOf(owned)

        for (query in listOf("атер", "(1984)", "[особлива]", ": [")) {
            assertEquals(query, books, books.matchingLibraryQuery(query))
        }
    }

    @Test
    fun metadataPunctuationDoesNotHideWordsFromCorrections() {
        val books = listOf(book("punctuation", "Книга", "Автор").copy(
            genre = "Жанр: фантастика",
            description = "Анотація: Подорож крізь час — мандрівка (незвичайна)"
        ).apply { seriesTitle = "Цикл — Дискосвіт" })

        for (query in listOf("podorozh", "Подоржо", "fantastyka", "dyskosvit", "nezvychaina")) {
            assertEquals(query, books, books.matchingLibraryQuery(query))
        }
    }

    @Test
    fun longDescriptionsKeepFullLiteralSearchWithBoundedCorrections() {
        val books = listOf(book("long", "Книга", "Автор").copy(
            description = "Подорож " + "далеко ".repeat(1000) + "Унікальна кінцівка"
        ))

        assertEquals(books, books.matchingLibraryQuery("podorozh"))
        assertEquals(books, books.matchingLibraryQuery("Унікальна кінцівка"))
        assertTrue(books.matchingLibraryQuery("unikalna").isEmpty())
    }


    @Test
    fun bothOfflineSurfacesPrioritizeTitleOverSeriesAndSearchTheSameFields() {
        val series = (1..5).map { book("series$it", "Акт $it", "Автор").apply { seriesTitle = "Відьмак" } }
        val rows = series + book("title", "Відьма і чаклун", "Ім’я").copy(
            genre = "Драма", description = "Карпатська полонина", narrator = "4read Voice Narrator"
        )
        val libraryRows = rows.map { LibraryBook(it, null, 0L, 0L, false) }
        for (q in listOf("Відь", "ідьм", "Драма", "полонина", "narrator", "В")) {
            val owned = rows.matchingLibraryQuery(q).map { it.id }
            val tab = filterAndSortLibrary(libraryRows, LibraryFilter.ALL, LibrarySort.TITLE, q).map { it.book.id }
            assertEquals(q, owned.toSet(), tab.toSet())
            if (q == "narrator") assertTrue(tab.isEmpty())
            else {
                assertEquals(q, "title", tab.first())
                assertEquals(q, "title", owned.first())
            }
        }
    }
}
