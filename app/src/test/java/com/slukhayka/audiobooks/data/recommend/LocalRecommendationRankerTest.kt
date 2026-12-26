package com.slukhayka.audiobooks.data.recommend

import org.junit.Assert.*
import org.junit.Test

class LocalRecommendationRankerTest {
    private fun book(id: String, genre: String = "", author: String = id, series: String = "", description: String = "") =
        RecommendationEngine.Candidate(id, id, author, genre, series, description)
    private fun signal(id: String, genre: String = "", author: String = id, weight: Double = 1.0) =
        RecommendationEngine.Signal(id, id, author, genre, weight = weight)

    @Test fun `folk tales keep their original hide key without a fictitious author cap`() {
        val catalog = (1..5).map { book("story-$it", "Казка", "Казка") }
        val ranker = LocalRecommendationRanker()
        assertEquals(5, ranker.rank(catalog, emptyList()).size)
        assertTrue(ranker.rank(catalog, emptyList(), excludedAuthors = setOf("Казка")).isEmpty())
    }

    @Test fun `collection labels alone do not count as a genre in light mode`() {
        val result = LocalRecommendationRanker(metadataOnly = true).rank(
            listOf(book("novella", "Новела Програма ЗНО"), book("song", "Пісня Програма ЗНО")),
            listOf(signal("seed", "Новела Програма ЗНО")))
        assertEquals("novella", result.first().candidate.id)
        assertEquals(0.0, result.last().semanticScore, 0.0)
    }

    @Test fun `low memory ranking avoids text vectors and preserves explicit vetoes`() {
        val catalog = listOf(book("seed", "Новела", description = "експедиція"),
            book("noise", description = "експедиція"), book("relevant", "Новела"), book("hidden", "Жахи"))
        val result = LocalRecommendationRanker(metadataOnly = true).rank(catalog,
            listOf(signal("seed", "Новела"), signal("bad", "Жахи", weight = -1.0)))
        assertEquals(listOf("relevant", "noise"), result.map { it.candidate.id })
        assertEquals(0.0, result.last().semanticScore, 0.0)
    }

    @Test fun `cancelled indexing stops before scoring and the next request can recover`() {
        val ranker = LocalRecommendationRanker()
        val catalog = (1..100).map { book("item-$it", "Новела") }
        val signals = listOf(signal("seed", "Новела"))
        var visits = 0
        assertThrows(java.util.concurrent.CancellationException::class.java) {
            ranker.rank(catalog, signals, checkActive = {
                if (++visits == 5) throw java.util.concurrent.CancellationException()
            })
        }
        assertEquals(5, visits)
        assertEquals(10, ranker.rank(catalog, signals).size)
    }

    @Test fun `a common first name alone is not a personal match`() {
        val result = LocalRecommendationRanker().rank(
            listOf(book("Кармелюк", author = "Михайло Старицький"),
                book("Камінний хрест", "Новела", "Василь Стефаник")),
            listOf(signal("Intermezzo", "Новела", "Михайло Коцюбинський")))
        assertEquals("Камінний хрест", result.first().candidate.title)
        assertEquals(0.0, result.last().semanticScore, 0.0)
        assertEquals("", result.last().reasonTitle)
    }

    @Test fun `separate interests beat unrelated source bestseller`() {
        val result = LocalRecommendationRanker().rank(
            listOf(book("history", "історія"), book("fantasy", "фентезі"), book("cook", "кулінарія")),
            listOf(signal("h", "історія"), signal("f", "фентезі")),
            popularityByWorkId = mapOf("cook" to 1.0), topN = 2)
        assertEquals(setOf("history", "fantasy"), result.map { it.candidate.id }.toSet())
        assertTrue(result.all { it.reasonTitle in setOf("h", "f") })
    }

    @Test fun `explicit dislike beats completion favorite and progress`() {
        val signal = RecommendationPersonalization.signalsFor(listOf(
            RecommendationPersonalization.WorkBehavior("bad", "bad", rating = 1,
                isFavorite = true, completed = true, relistened = true, progressFraction = .9)
        ), 0).single()
        assertTrue(signal.weight < 0)
    }

    @Test fun `negative taste vetoes even popular exploration`() {
        val result = LocalRecommendationRanker().rank(
            listOf(book("horror", "жахи"), book("history", "історія")),
            listOf(signal("bad", "жахи", weight = -1.2)),
            popularityByWorkId = mapOf("horror" to 1.0), sourceLabelsByWorkId = mapOf("horror" to "source"))
        assertEquals(listOf("history"), result.map { it.candidate.id })
    }

    @Test fun `reduce similar overrides favorite and completion signals for the same work`() {
        val positive = RecommendationPersonalization.signalsFor(listOf(
            RecommendationPersonalization.WorkBehavior("seed", "seed", genre = "жахи",
                isFavorite = true, completed = true)
        ), 0).single()
        val negative = positive.copy(weight = -1.0)
        for (signals in listOf(listOf(positive, negative), listOf(negative, positive))) {
            val result = LocalRecommendationRanker().rank(
                listOf(book("horror", "жахи"), book("history", "історія")), signals,
                popularityByWorkId = mapOf("horror" to 1.0))
            assertEquals(listOf("history"), result.map { it.candidate.id })
        }
    }

    @Test fun `explicit dislike on one edition overrides positive behavior on another`() {
        val liked = RecommendationPersonalization.WorkBehavior("seed", "seed",
            isFavorite = true, completed = true)
        val disliked = liked.copy(isFavorite = false, completed = false, rating = 2)
        for (editions in listOf(listOf(liked, disliked), listOf(disliked, liked))) {
            val signal = RecommendationPersonalization.signalsFor(editions, 0).single()
            assertEquals(-.8, signal.weight, 0.0)
        }
    }

    @Test fun `known hidden author and duplicates never return`() {
        val candidate = book("ok")
        val result = LocalRecommendationRanker().rank(
            listOf(book("known"), book("hidden", author = "  ІВАН! "), candidate, candidate),
            emptyList(), excludedWorkIds = setOf("known"), excludedAuthors = setOf("Іван"))
        assertEquals(listOf("ok"), result.map { it.candidate.id })
    }

    @Test fun `cold start rotates daily but is stable within day and caps authors and series`() {
        val candidates = (1..60).map { book("$it", author = "author${it / 3}", series = "series${it / 2}") }
        val engine = LocalRecommendationRanker()
        val first = engine.rank(candidates, emptyList(), nowEpochMs = 86_400_000)
        assertEquals(first, engine.rank(candidates.reversed(), emptyList(), nowEpochMs = 86_400_001))
        assertNotEquals(first.map { it.candidate.id }, engine.rank(candidates, emptyList(), nowEpochMs = 172_800_000).map { it.candidate.id })
        assertEquals(10, first.size)
        assertTrue(first.groupBy { it.candidate.author }.values.all { it.size <= 2 })
        assertEquals(first.size, first.distinctBy { it.candidate.series }.size)
        assertTrue(first.all { it.isExploration && it.reasonTitle.isEmpty() })
    }

    @Test fun `rare description terms retrieve relevant work and corpus updates invalidate index`() {
        val seed = book("seed", description = "археолог експедиція руїни")
        val match = book("match", description = "археолог експедиція руїни")
        val engine = LocalRecommendationRanker()
        val result = engine.rank(listOf(seed, match, book("noise", description = "рецепти випічка кухня")), listOf(signal("seed")), topN = 1)
        assertEquals("match", result.single().candidate.id)
        val updated = engine.rank(listOf(seed, book("new", description = "археолог експедиція руїни")), listOf(signal("seed")), topN = 1)
        assertEquals("new", updated.single().candidate.id)
    }

    @Test fun `progress tier boundaries refresh recommendations`() {
        val base = RecommendationRefreshPolicy.WorkSignal("work", false, true, false)
        assertNotEquals(RecommendationRefreshPolicy.libraryKey(listOf(base)),
            RecommendationRefreshPolicy.libraryKey(listOf(base.copy(progressTier = 1))))
        assertNotEquals(RecommendationRefreshPolicy.libraryKey(listOf(base.copy(progressTier = 1))),
            RecommendationRefreshPolicy.libraryKey(listOf(base.copy(progressTier = 2))))
    }

    @Test fun `ten thousand works do not require warmup or model`() {
        val candidates = (1..10_000).map { book("$it", genre = if (it % 2 == 0) "історія" else "фентезі") }
        val engine = LocalRecommendationRanker()
        val start = System.nanoTime()
        val result = engine.rank(candidates, listOf(signal("seed", "історія")))
        println("Local rank 10000 works: ${(System.nanoTime() - start) / 1_000_000} ms (host JVM, not a phone)")
        assertEquals(10, result.size)
        assertTrue(result.take(8).all { it.candidate.genre == "історія" })
    }
}
