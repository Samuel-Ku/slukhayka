package com.slukhayka.audiobooks.data.recommend

import com.slukhayka.audiobooks.data.db.CatalogEditionMetadata
import com.slukhayka.audiobooks.data.db.WorkEntity
import com.slukhayka.audiobooks.data.db.WorkFacts
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * #732 / ADR-0041 — the recommendation pool is the local Mirror, including
 * Works the listener has not imported yet; the card id is the Work key the
 * ordinary coordinator resolves on tap.
 */
class RecommendationCandidatesTest {
    @Test
    fun `a disliked catalog work stays out of discoveries after library removal`() {
        val works = listOf(work("review-id", "card-key", "Новела"))
        val behaviors = catalogRatings(works, mapOf("review-id" to 1), emptyMap())
        val signals = RecommendationPersonalization.signalsFor(behaviors, 0L)
        assertEquals("card-key", signals.single().id)
        assertEquals(-1.2, signals.single().weight, 0.0)
        val candidates = recommendationCandidates(works)
        assertEquals(0, LocalRecommendationRanker().rank(candidates, signals).size)
        assertEquals(1, LocalRecommendationRanker().rank(candidates, emptyList()).size)
    }


    private fun work(
        id: String,
        mergeKey: String,
        title: String,
        author: String = "Автор",
        seriesTitle: String? = null,
        coverImageUrl: String? = null
    ) = WorkEntity(
        id = id,
        mergeKey = mergeKey,
        title = title,
        author = author,
        seriesTitle = seriesTitle,
        coverImageUrl = coverImageUrl,
        addedAt = 0L
    )

    @Test
    fun `pool covers owned and not-yet-imported mirror works alike`() {
        val candidates = recommendationCandidates(
            listOf(
                work("w-owned", "кобзар|шевченко", "Кобзар"),
                work(
                    "w-mirror",
                    "гіперіон|сімонс",
                    "Гіперіон",
                    seriesTitle = "Гіперіон",
                    coverImageUrl = "https://cdn/hyperion.jpg"
                )
            )
        )

        assertEquals(listOf("кобзар|шевченко", "гіперіон|сімонс"), candidates.map { it.id })
        assertEquals("Гіперіон", candidates[1].series)
        assertEquals("https://cdn/hyperion.jpg", candidates[1].coverImageUrl)
    }

    @Test
    fun `a blank merge key falls back to the work id`() {
        val candidates = recommendationCandidates(listOf(work("source-42", "", "Без ключа")))

        assertEquals("source-42", candidates.single().id)
    }

    @Test
    fun `unknown series and cover stay absent, never invented`() {
        val candidate = recommendationCandidates(listOf(work("w1", "mk1", "Книга"))).single()

        assertNull(candidate.coverImageUrl)
        assertEquals("", candidate.series)
    }
    @Test
    fun `known genre and description enter the embedding text, missing ones stay absent`() {
        val candidates = recommendationCandidates(
            listOf(
                work("w1", "кобзар|шевченко", "Кобзар"),
                work("w2", "гіперіон|сімонс", "Гіперіон")
            ),
            facts = mapOf(
                "кобзар|шевченко" to WorkFacts(
                    mergeKey = "кобзар|шевченко",
                    genre = "Поезія",
                    description = "Збірка віршів"
                )
            )
        )

        val owned = candidates.first { it.id == "кобзар|шевченко" }
        assertEquals("Поезія", owned.genre)
        assertEquals("Збірка віршів", owned.description)
        assertEquals(true, owned.text.contains("Поезія"))

        val mirror = candidates.first { it.id == "гіперіон|сімонс" }
        assertEquals("", mirror.genre)
        assertEquals("", mirror.description)
    }
    @Test
    fun `warm-up prioritises the library, then active feeds, then the rest`() {
        val candidates = listOf("zzz", "bbb", "ccc", "aaa").map {
            RecommendationEngine.Candidate(id = it, title = it)
        }

        val ordered = orderedForWarmUp(
            candidates,
            libraryKeys = setOf("ccc"),
            activeFeedKeys = setOf("bbb", "zzz")
        )

        assertEquals(listOf("ccc", "bbb", "zzz", "aaa"), ordered.map { it.id })
    }
    @Test
    fun `content languages exclude only works whose every rendition is known and outside selection`() {
        val works = listOf("uk", "en", "mixed", "unknown", "missing", "blank").map {
            work(it, "key-$it", it)
        }
        fun edition(workId: String, language: String?) = CatalogEditionMetadata(
            workId, "key-$workId", "$workId-$language", language, null
        )
        val editions = listOf(
            edition("uk", "uk"), edition("en", "en"),
            edition("mixed", "en"), edition("mixed", "uk"),
            edition("unknown", "en"), edition("unknown", null),
            edition("blank", "")
        )
        fun candidates(selection: Set<String>) = recommendationCandidates(
            recommendationWorksInContentLanguages(works, editions, selection)
        ).map { it.id }

        assertEquals(listOf("key-uk", "key-mixed", "key-unknown", "key-missing", "key-blank"),
            candidates(setOf("uk")))
        assertEquals(listOf("key-en", "key-mixed", "key-unknown", "key-missing", "key-blank"),
            candidates(setOf("en")))
        assertEquals(works.map { it.mergeKey }, candidates(setOf("uk", "en")))
        assertEquals(works.map { it.mergeKey }, candidates(emptySet()))
    }

    @Test
    fun `the same mirror pool follows changed selection and edition claims`() = runBlocking {
        val works = MutableStateFlow(listOf(work("w", "key", "Work")))
        val editions = MutableStateFlow(listOf(CatalogEditionMetadata("w", "key", "e", "en", null)))
        val selection = MutableStateFlow(setOf("uk"))
        val pool = combine(works, editions, selection, ::recommendationWorksInContentLanguages)
        assertEquals(emptyList<WorkEntity>(), pool.first())
        selection.value = setOf("uk", "en")
        assertEquals(works.value, pool.first())
        selection.value = setOf("uk")
        assertEquals(emptyList<WorkEntity>(), pool.first())
        editions.value = listOf(CatalogEditionMetadata("w", "key", "e", null, null))
        assertEquals(works.value, pool.first())
    }

}
