package com.slukhayka.audiobooks.data.source

import com.slukhayka.audiobooks.testing.FakeFetcher
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A (spec `2026-09-10-remove-4read-source`), spec-51 (#742) — LibriVox bulk
 * depth on the T1-verified transports, no new endpoint:
 * - the librivox.org feed admits every MAPPED language (the tags map in the
 *   registry already carries "Ukrainian"), an unknown language keeps an
 *   honest absent language rather than hiding the record (US17);
 * - the catalogue is PAGINATED through the api's own `offset` parameter,
 *   bounded by an explicit page budget — never an unbounded crawl.
 */
class LibriVoxCatalogTest {

    private fun fixture(name: String): String {
        val resource = javaClass.classLoader?.getResource("fixtures/$name")
            ?: throw IllegalStateException("Missing fixture $name")
        return resource.readText()
    }

    private fun url(offset: Int, limit: Int) =
        "https://librivox.org/api/feed/audiobooks/?format=json&limit=$limit&offset=$offset"

    @Test
    fun `catalog admits ukrainian records through the mapped language table`() = runBlocking {
        // Same live mixed payload (English + German): with the language table
        // admitted, the German records keep their real language instead of
        // being dropped, and the English ones stay as before.
        val adapter = LibriVoxAdapter(
            FakeFetcher(
                mapOf(url(0, 8) to fixture("librivox-api-feed-mixed.json"))
            )
        )

        val cards = adapter.fetchCatalog(8)

        // All 8 records are admitted: 6 English + 2 German (mapped, not hidden).
        assertEquals(8, cards.size)
        assertTrue(cards.all { it.language.isNotBlank() })
        assertTrue(cards.all { it.sourceId == "librivox" })
    }

    @Test
    fun `unknown api language keeps the card with an absent language`() = runBlocking {
        // A crafted record whose language word has no table entry: the card
        // survives with language = "" — visible under any selection (US17),
        // never hidden, never guessed.
        val json = """
            {"books":[
              {"title":"Книга","language":"Swahili","url_librivox":"https://librivox.org/x",
               "url_zip_file":"https://archive.org/compress/knyha_2601_librivox/128kb/mp3.zip",
               "totaltimesecs":120.0,
               "authors":[{"first_name":"Хтось","last_name":"Інший"}]}
            ]}
        """.trimIndent()
        val adapter = LibriVoxAdapter(FakeFetcher(mapOf(url(0, 1) to json)))

        val cards = adapter.fetchCatalog(1)

        assertEquals(1, cards.size)
        assertEquals("", cards.single().language)
    }

    @Test
    fun `catalog pages through the api offset until the limit`() = runBlocking {
        val page1 = """
            {"books":[
              {"title":"Книга А","description":"<p>Полярна експедиція</p>","language":"English","url_librivox":"https://librivox.org/a",
               "url_zip_file":"https://archive.org/compress/knyha_a_2601_librivox/128kb/mp3.zip",
               "totaltimesecs":60,"authors":[{"first_name":"Автор","last_name":"А"}]}
            ]}
        """.trimIndent()
        val page2 = """{"books":[]}"""
        val fetcher = FakeFetcher(mapOf(url(0, 3) to page1, url(1, 3) to page2))

        val cards = LibriVoxAdapter(fetcher).fetchCatalog(3)

        // Page 1 has one admitted record, page 2 is empty -> the pass stops.
        assertEquals(1, cards.size)
        assertEquals("Книга А", cards.single().title)
        assertEquals("Полярна експедиція", cards.single().description)
        assertEquals("https://archive.org/details/knyha_a_2601_librivox", cards.single().url)
    }

    @Test
    fun `catalog drops russian records - the one standing admission exclusion`() = runBlocking {
        // Spec-51 (#742): «усе, крім російської» is an admission rule, not a
        // listener preference — the Russian record never becomes a card, so
        // no selection (not even «Усі») can surface it. The German record is
        // admitted with its real language by the same pass.
        val json = """
            {"books":[
              {"title":"Война и мир","language":"Russian","url_librivox":"https://librivox.org/voina-i-mir",
               "url_zip_file":"https://archive.org/compress/voina_i_mir_2601_librivox/128kb/mp3.zip",
               "totaltimesecs":100.0,"authors":[{"first_name":"Лев","last_name":"Толстой"}]},
              {"title":"Die Schatzinsel","language":"German","url_librivox":"https://librivox.org/die-schatzinsel",
               "url_zip_file":"https://archive.org/compress/die_schatzinsel_2601_librivox/128kb/mp3.zip",
               "totaltimesecs":200.0,"authors":[{"first_name":"Robert Louis","last_name":"Stevenson"}]}
            ]}
        """.trimIndent()
        val adapter = LibriVoxAdapter(FakeFetcher(mapOf(url(0, 2) to json)))

        val cards = adapter.fetchCatalog(2)

        assertEquals(1, cards.size)
        assertEquals("Die Schatzinsel", cards.single().title)
        assertEquals("de", cards.single().language)
    }

    @Test
    fun `short and excluded pages advance by raw size and respect the API cap`() = runBlocking {
        fun page(id: String, language: String) = """
            {"books":[{"title":"$id","language":"$language","url_zip_file":"https://archive.org/compress/$id/x"}]}
        """
        val adapter = LibriVoxAdapter(FakeFetcher(mapOf(
            url(0, 500) to page("a", "English"),
            url(1, 500) to page("b", "Russian"),
            url(2, 500) to page("c", "German"),
            url(3, 500) to page("c", "German")
        )))
        assertEquals(listOf("a", "c"), adapter.fetchCatalog(501).map { it.title })
    }
}
