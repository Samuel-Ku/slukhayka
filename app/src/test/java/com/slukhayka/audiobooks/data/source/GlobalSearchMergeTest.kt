package com.slukhayka.audiobooks.data.source

import com.slukhayka.audiobooks.testing.FakeFetcher
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure model seam (spec-10 T4): global-search result aggregation. Tests
 * external behaviour only — dedup across sources, one card per Work,
 * deterministic ordering, blank handling. No network, no Room.
 */
class GlobalSearchMergeTest {

    @Test
    fun `series volumes remain four cards while narration duplicates share a card`() {
        val series = "Хроніки Корума"
        val volumes = listOf("Меч", "Світ", "Доля", "Браслет").map { volume ->
            book("$series: $volume", "Майкл Муркок", "soundbooks").copy(seriesTitle = series)
        }
        val duplicate = volumes.first().copy(sourceId = "lihtar", url = "https://lihtar.example/mech", narrator = "Інший голос")
        val merged = mergeGlobalSearchResults(volumes + duplicate)
        assertEquals(4, merged.size)
        assertEquals(4, merged.map { it.mergeKey }.distinct().size)
        assertEquals(2, merged.single { it.title.endsWith("Меч") }.sources.size)
        assertEquals(5, merged.flatMap { it.sources }.map { it.editionId }.distinct().size)
    }

    @Test
    fun `sources expose shared Edition only when narrator identity matches`() {
        val merged = mergeGlobalSearchResults(
            listOf(
                book("Книга", "Автор", "soundbooks").copy(narrator = "Читець"),
                book("Книга", "Автор", "audiobookmp3").copy(narrator = "Читець"),
                book("Книга", "Автор", "fourread").copy(narrator = "Інший")
            )
        ).single()

        assertEquals(merged.sources[0].editionId, merged.sources[1].editionId)
        assertTrue(merged.sources[0].editionId != merged.sources[2].editionId)
    }

    @Test
    fun `member edition ids carry the rendition language - languages never collide`() {
        // R1 (#508): the stored Edition id is `hash(mergeKey|narrator|language)`
        // now — a card id computed without the language can never match the
        // local row, and two languages of one Work would collapse into one
        // rendition identity. The member's language rides the id.
        val merged = mergeGlobalSearchResults(
            listOf(
                book("Книга", "Автор", "soundbooks").copy(narrator = "Читець", language = "uk"),
                book("Книга", "Автор", "librivox").copy(narrator = "Читець", language = "en")
            )
        ).single()

        val ukId = merged.sources.first { it.sourceId == "soundbooks" }.editionId
        val enId = merged.sources.first { it.sourceId == "librivox" }.editionId
        assertTrue(ukId != enId)
        assertEquals(
            com.slukhayka.audiobooks.data.EditionId.forBook(
                com.slukhayka.audiobooks.data.merge.MergeKey.keyFor("Книга", "Автор"), "", "Читець", "uk"
            ),
            ukId
        )
        // A language-less member keeps the legacy "" id — the legacy anchor.
        val legacy = mergeGlobalSearchResults(
            listOf(book("Книга", "Автор", "soundbooks").copy(narrator = "Читець"))
        ).single().sources.single()
        assertEquals(
            com.slukhayka.audiobooks.data.EditionId.forBook(
                com.slukhayka.audiobooks.data.merge.MergeKey.keyFor("Книга", "Автор"), "", "Читець", ""
            ),
            legacy.editionId
        )
    }

    private fun book(
        title: String,
        author: String,
        sourceId: String,
        url: String = "https://example.com/$sourceId/$title"
    ) = SourceBook(title = title, author = author, url = url, sourceId = sourceId)

    @Test
    fun `same work found on two sources becomes one card with two badges`() {
        val results = listOf(
            book("Кобзар", "Тарас Шевченко", "lihtar", "https://lihtar.in.ua/kobzar.html"),
            book("КОБЗАР", "Тарас Шевченко", "soundbooks", "https://sound-books.net/kobzar.html")
        )

        val merged = mergeGlobalSearchResults(results)

        assertEquals(1, merged.size)
        val card = merged.single()
        assertEquals("Кобзар", card.title)
        assertEquals(listOf("soundbooks", "lihtar"), card.sources.map { it.sourceId })
        assertEquals(listOf("Sound-Books", "Lihtar"), card.sources.map { it.sourceName })
    }

    @Test
    fun `sluhayua result merges with the same work and carries the Sluhay badge`() {
        val results = listOf(
            book("Кобзар", "Тарас Шевченко", "lihtar", "https://lihtar.in.ua/kobzar.html"),
            book("Кобзар", "Тарас Шевченко", "sluhayua", "https://sluhay.com.ua/4508492:taras-shevchenko-Єretik")
        )

        val merged = mergeGlobalSearchResults(results)

        assertEquals(1, merged.size)
        val card = merged.single()
        assertEquals(listOf("sluhayua", "lihtar"), card.sources.map { it.sourceId })
        assertEquals(listOf("Sluhay UA", "Lihtar"), card.sources.map { it.sourceName })
    }

    @Test
    fun `different narrations merge into one card with both sources`() {
        val results = listOf(
            book("Кобзар", "Тарас Шевченко", "lihtar").copy(narrator = "Валерій Завалко"),
            book("Кобзар", "Тарас Шевченко", "soundbooks").copy(narrator = "Богдан Бенюк")
        )

        val merged = mergeGlobalSearchResults(results)

        // ADR-0010: the Work is bibliographic — both narrations are ONE card
        // carrying both sources (the narrator differentiates Editions, not
        // cards).
        assertEquals(1, merged.size)
        assertEquals(listOf("soundbooks", "lihtar"), merged.single().sources.map { it.sourceId })
    }

    @Test
    fun `blank author rows stay separate and never merge`() {
        val results = listOf(
            book("Кобзар", "Тарас Шевченко", "lihtar"),
            book("Кобзар", "", "soundbooks"),
            book("Кобзар", "", "lihtar", "https://lihtar.in.ua/other-url")
        )

        val merged = mergeGlobalSearchResults(results)

        // The author-less feed rows fall back to (sourceId, url): the two
        // lihtar/soundbooks rows are different urls, so three cards total.
        assertEquals(3, merged.size)
    }

    @Test
    fun `duplicate results from one source collapse into one badge`() {
        val dup = book("Кобзар", "Тарас Шевченко", "lihtar")
        val merged = mergeGlobalSearchResults(listOf(dup, dup.copy(url = "https://lihtar.in.ua/kobzar.html#top")))

        assertEquals(1, merged.size)
        assertEquals(1, merged.single().sources.size)
    }

    @Test
    fun `results are ordered by title case-insensitively`() {
        val results = listOf(
            book("Темна матерія", "Блейк Крауч", "soundbooks"),
            book("Антологія", "Різні", "lihtar"),
            book("Зоряний пил", "Ніл Гейман", "lihtar")
        )

        val titles = mergeGlobalSearchResults(results).map { it.title }

        assertEquals(listOf("Антологія", "Зоряний пил", "Темна матерія"), titles)
    }

    @Test
    fun `junk rows with blank title or url are dropped`() {
        val results = listOf(
            book("", "Автор", "lihtar"),
            book("Книга", "Автор", "lihtar", ""),
            book("Нормальна", "Автор", "lihtar")
        )

        val merged = mergeGlobalSearchResults(results)

        assertEquals(1, merged.size)
        assertEquals("Нормальна", merged.single().title)
    }

    @Test
    fun `empty input yields empty output`() {
        assertTrue(mergeGlobalSearchResults(emptyList()).isEmpty())
    }

    @Test
    fun `search result title is scrubbed of SEO suffixes`() {
        val merged = mergeGlobalSearchResults(
            listOf(book("Кобзар - аудіокнига слухати онлайн", "Тарас Шевченко", "lihtar"))
        )

        assertEquals("Кобзар", merged.single().title)
    }

    /**
     * Spec-42 #439 — the real effect: once [FourReadAdapter] takes the author
     * from the SECOND subtitle (not genres), a search hit with the real
     * Cyrillic author merges into the same Work card as the book found on
     * sound-books under the same "title|author" merge key. With genres as the
     * author the cards would stay separate and search would look empty.
     */
    @Test
    fun `search hit with real author merges with the same work on another source`() = kotlinx.coroutines.runBlocking {
        // #812 — раніше влучання розбирав HTML адаптером забороненого
        // джерела. Правило «автор із ДРУГОГО підзаголовка, не з жанрів»
        // належить саме йому й лишається в ньому; а цей тест перевіряє
        // ЗЛИТТЯ пошукового влучання з тим самим твором з іншого джерела —
        // тож влучання будуємо прямо, без залежності від того адаптера.
        val hit = book(
            "Кобзар", "Тарас Шевченко", "lihtar",
            "https://lihtar.in.ua/5359-taras-shevchenko-kobzar.html"
        )

        val merged = mergeGlobalSearchResults(
            listOf(
                hit,
                book("Кобзар", "Тарас Шевченко", "soundbooks", "https://sound-books.net/kobzar.html")
            )
        )

        // One card, the real author, both sources — not a split single-source card.
        assertEquals(1, merged.size)
        assertEquals("Тарас Шевченко", merged.single().author)
        assertEquals(listOf("soundbooks", "lihtar"), merged.single().sources.map { it.sourceId })
    }
}
