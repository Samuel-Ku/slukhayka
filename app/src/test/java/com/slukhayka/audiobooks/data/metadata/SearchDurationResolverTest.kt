package com.slukhayka.audiobooks.data.metadata

import com.slukhayka.audiobooks.data.EditionId
import com.slukhayka.audiobooks.data.db.AudiobookEntity
import com.slukhayka.audiobooks.data.db.EditionEntity
import com.slukhayka.audiobooks.data.source.GlobalSearchResult
import com.slukhayka.audiobooks.data.source.GlobalSearchSource
import com.slukhayka.audiobooks.data.source.UNKNOWN_SOURCE_ID
import com.slukhayka.audiobooks.testing.FakeAudiobookDao
import com.slukhayka.audiobooks.testing.FakeSharedBookMetaStore
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Spec-30 T2 (#217) — the search-card duration resolver over the seam: the
 * client-first precedence (locally known → shared cache, fill-the-gap only),
 * ONE batched shared read for the visible cards (never a request per book),
 * mirroring of shared hits into the local database through the existing
 * duration write path, and degrade-never on a missing/throwing store.
 * Prior art: the universe store fixture tests.
 */
class SearchDurationResolverTest {

    private fun book(
        id: String,
        title: String,
        author: String = "Автор",
        narrator: String = "Читець",
        sourceUrl: String = "https://4read.org/$id.html",
        totalDurationSeconds: Long = 0L,
        mergeKey: String = ""
    ): AudiobookEntity = AudiobookEntity(
        id = id,
        title = title,
        author = author,
        narrator = narrator,
        description = "",
        coverDrawableRes = 0,
        genre = "",
        sourceUrl = sourceUrl,
        totalDurationSeconds = totalDurationSeconds
    ).also { it.mergeKey = mergeKey }

    private suspend fun libraryWith(vararg books: AudiobookEntity): FakeAudiobookDao {
        val dao = FakeAudiobookDao(books = books.toList())
        for (row in books) {
            dao.insertEdition(
                EditionEntity(
                    id = EditionId.forBook(row.mergeKey, row.sourceUrl, row.narrator, row.language),
                    workId = row.id,
                    narrator = row.narrator,
                    language = row.language
                )
            )
        }
        return dao
    }

    private fun card(
        title: String,
        author: String = "Автор",
        narrator: String = "Читець",
        mergeKey: String = "${title.lowercase()}|${author.lowercase()}",
        url: String = "https://4read.org/${title.lowercase()}.html",
        language: String = "",
        editionId: String = ""
    ) = GlobalSearchResult(
        title = title,
        author = author,
        narrator = narrator,
        mergeKey = mergeKey,
        sources = listOf(GlobalSearchSource("4read", "4read", url, editionId, language))
    )

    // ---------------------------------------------------------------------
    // Locally known wins — the shared cache never overrides the listener
    // ---------------------------------------------------------------------

    @Test
    fun `a locally known duration wins and the shared store is not consulted`() = runBlocking {
        val dao = libraryWith(book("b1", "Книга", totalDurationSeconds = 7_200L, mergeKey = "книга|автор"))
        val store = FakeSharedBookMetaStore(durationHits = mapOf("edition-of-book" to 99L))
        val resolver = SearchDurationResolver(dao, store)

        val resolved = resolver.resolve(listOf(card("Книга")))

        // The card carries the LOCAL value, not the shared one.
        assertEquals(7_200L, resolved[0].durationSeconds)
        // The shared tier was never touched — no batch, no singles.
        assertTrue(store.durationBatches.isEmpty())
        assertTrue(store.durationSingles.isEmpty())
        // And the local row was not overwritten.
        assertEquals(7_200L, dao.getAudiobookById("b1")!!.totalDurationSeconds)
    }

    // ---------------------------------------------------------------------
    // Shared fills the gap only
    // ---------------------------------------------------------------------

    @Test
    fun `a shared hit fills a card with no local row`() = runBlocking {
        val dao = FakeAudiobookDao() // empty library — the book was never imported
        val url = "https://4read.org/kniga.html"
        val editionId = EditionId.forBook("книга|автор", url, "Читець")
        val store = FakeSharedBookMetaStore(durationHits = mapOf(editionId to 5_400L))
        val resolver = SearchDurationResolver(dao, store)

        val resolved = resolver.resolve(listOf(card("Книга", url = url)))

        assertEquals(5_400L, resolved[0].durationSeconds)
        assertEquals(listOf(listOf(editionId)), store.durationBatches)
        assertTrue(store.durationSingles.isEmpty())
    }

    @Test
    fun `a shared miss leaves the card without a duration`() = runBlocking {
        val dao = FakeAudiobookDao()
        val store = FakeSharedBookMetaStore(durationHits = emptyMap())
        val resolver = SearchDurationResolver(dao, store)

        val resolved = resolver.resolve(listOf(card("Книга")))

        assertNull(resolved[0].durationSeconds)
    }

    @Test
    fun `one Work and narrator keep separate language totals in search and the local mirror`() = runBlocking {
        val key = "книга|автор"
        val uk = EditionId.forBook(key, "a", "Читець", "uk")
        val en = EditionId.forBook(key, "b", "Читець", "en")
        val dao = libraryWith(
            book("a", "Книга", narrator = "Читець", mergeKey = key).also { it.language = "uk" },
            book("b", "Книга", narrator = "Читець", mergeKey = key).also { it.language = "en" }
        )
        val store = FakeSharedBookMetaStore(durationHits = mapOf(uk to 3_600L, en to 5_400L))
        val resolver = SearchDurationResolver(dao, store)
        val cards = listOf(
            card("Книга", narrator = "Читець", language = "uk_UA"),
            card("Книга", narrator = "Читець", language = "English")
        )

        assertEquals(listOf(3_600L, 5_400L), resolver.resolve(cards).map { it.durationSeconds })
        assertEquals(listOf(listOf(uk, en)), store.durationBatches)
        assertEquals(3_600L, dao.getAudiobookById("a")!!.totalDurationSeconds)
        assertEquals(5_400L, dao.getAudiobookById("b")!!.totalDurationSeconds)
        assertEquals(listOf(5_400L, 3_600L), resolver.resolve(cards.reversed()).map { it.durationSeconds })
        assertEquals(1, store.durationBatches.size)
    }

    @Test
    fun `known language never falls back to the untagged Edition but unknown still reads it`() = runBlocking {
        val untagged = EditionId.forBook("книга|автор", "a", "Читець")
        val english = EditionId.forBook("книга|автор", "b", "Читець", "en")
        val store = FakeSharedBookMetaStore(durationHits = mapOf(untagged to 4_200L))
        val resolver = SearchDurationResolver(FakeAudiobookDao(), store)

        assertNull(resolver.resolve(listOf(card("Книга", language = "en-US"))).single().durationSeconds)
        assertEquals(listOf(listOf(english)), store.durationBatches)
        assertEquals(4_200L, resolver.resolve(listOf(card("Книга"))).single().durationSeconds)
    }

    @Test
    fun `a member Edition wins over the card narrator and mixed Editions have no single total`() = runBlocking {
        val first = EditionId.forBook("книга|автор", "a", "Наратор А", "uk")
        val second = EditionId.forBook("книга|автор", "b", "Наратор Б", "uk")
        val store = FakeSharedBookMetaStore(durationHits = mapOf(first to 4_200L, second to 5_400L))
        val resolver = SearchDurationResolver(FakeAudiobookDao(), store)
        val one = card("Книга", editionId = first)
        val another = one.sources.single().copy(url = "https://example.org/b", editionId = second)
        val mixed = one.copy(sources = one.sources + another)

        assertNull(resolver.resolve(listOf(mixed)).single().durationSeconds)
        assertTrue(store.durationBatches.isEmpty())
        assertEquals(4_200L, resolver.resolve(listOf(one)).single().durationSeconds)
        assertEquals(listOf(listOf(first)), store.durationBatches)
    }

    @Test
    fun `a missing Work key uses the Source URL even for a member with a provisional id`() = runBlocking {
        val url = "https://4read.org/standalone"
        val key = EditionId.forBook("", url, "4read narrator", "en")
        val store = FakeSharedBookMetaStore(durationHits = mapOf(key to 7_200L))
        val result = card("Книга", narrator = "", mergeKey = "", url = url, language = "eng", editionId = "provisional")

        val resolved = SearchDurationResolver(FakeAudiobookDao(), store).resolve(listOf(result))

        assertEquals(7_200L, resolved.single().durationSeconds)
        assertEquals(listOf(listOf(key)), store.durationBatches)
    }

    @Test
    fun `a keyless unknown Source keeps its narrator empty`() = runBlocking {
        val url = "https://example.org/standalone"
        val key = EditionId.forBook("", url)
        val store = FakeSharedBookMetaStore(durationHits = mapOf(key to 5_400L))
        val result = card("Книга", narrator = "", mergeKey = "").copy(
            sources = listOf(GlobalSearchSource(UNKNOWN_SOURCE_ID, "", url))
        )

        val resolved = SearchDurationResolver(FakeAudiobookDao(), store).resolve(listOf(result))

        assertEquals(5_400L, resolved.single().durationSeconds)
        assertEquals(listOf(listOf(key)), store.durationBatches)
    }

    // ---------------------------------------------------------------------
    // Batching — one shared read for the visible cards, never per book
    // ---------------------------------------------------------------------

    @Test
    fun `gap cards are resolved in ONE batched read, never one request per card`() = runBlocking {
        val dao = FakeAudiobookDao()
        val store = FakeSharedBookMetaStore()
        val resolver = SearchDurationResolver(dao, store)

        resolver.resolve((1..25).map { i -> card("Книга $i") })

        // Exactly one batch call covering all gap ids (the visible page), no
        // single-id calls at all.
        assertEquals(1, store.durationBatches.size)
        assertEquals(25, store.durationBatches[0].size)
        assertTrue(store.durationSingles.isEmpty())
    }

    // ---------------------------------------------------------------------
    // Mirroring — a shared hit lands in the local row via the write path
    // ---------------------------------------------------------------------

    @Test
    fun `a shared hit mirrors into a local row with unknown duration`() = runBlocking {
        val dao = libraryWith(book("b1", "Книга", totalDurationSeconds = 0L, mergeKey = "книга|автор"))
        val url = "https://4read.org/kniga.html"
        val editionId = EditionId.forBook("книга|автор", url, "Читець")
        val store = FakeSharedBookMetaStore(durationHits = mapOf(editionId to 10_800L))
        val resolver = SearchDurationResolver(dao, store)

        val resolved = resolver.resolve(listOf(card("Книга", url = url)))

        assertEquals(10_800L, resolved[0].durationSeconds)
        // The local row now carries the shared value (the existing write path).
        assertEquals(10_800L, dao.getAudiobookById("b1")!!.totalDurationSeconds)
    }

    // ---------------------------------------------------------------------
    // Degrade-never
    // ---------------------------------------------------------------------

    @Test
    fun `a throwing shared store degrades silently - cards stay unchanged`() = runBlocking {
        val dao = libraryWith(book("b1", "Книга", totalDurationSeconds = 0L, mergeKey = "книга|автор"))
        val store = FakeSharedBookMetaStore(throwOnDurationBatch = true)
        val resolver = SearchDurationResolver(dao, store)

        val resolved = resolver.resolve(listOf(card("Книга")))

        assertNull(resolved[0].durationSeconds)
        // No crash, no fabricated number, local row untouched.
        assertEquals(0L, dao.getAudiobookById("b1")!!.totalDurationSeconds)
    }

    @Test
    fun `no shared store means the resolver is a no-op`() = runBlocking {
        val dao = libraryWith(book("b1", "Книга", totalDurationSeconds = 0L, mergeKey = "книга|автор"))
        val resolver = SearchDurationResolver(dao, null)

        val resolved = resolver.resolve(listOf(card("Книга")))

        assertNull(resolved[0].durationSeconds)
    }
}
