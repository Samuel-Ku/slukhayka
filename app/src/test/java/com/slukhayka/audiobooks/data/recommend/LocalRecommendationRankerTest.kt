package com.slukhayka.audiobooks.data.recommend

import org.junit.Assert.*
import org.junit.Test

class LocalRecommendationRankerTest {
    private fun book(id: String, genre: String = "", author: String = id, series: String = "", description: String = "") =
        RecommendationEngine.Candidate(id, id, author, genre, series, description)
    private fun signal(id: String, genre: String = "", author: String = id, weight: Double = 1.0) =
        RecommendationEngine.Signal(id, id, author, genre, weight = weight)

    @Test fun `verified recording headers and a shared first name do not create lexical affinity`() {
        val catalog = listOf(
            book("Voyage", author = "Alice North", description = "LibriVox recording of Voyage by Alice North. Glacier"),
            book("Seaside", author = "Alice West", description = "LibriVox recording of Seaside by Alice West. Dolphins"),
            book("Mountain", author = "Sam Green", description = "Glacier")
        )
        val results = LocalRecommendationRanker().rank(catalog, listOf(signal("Voyage", author = "Alice North")))
            .associateBy { it.candidate.id }
        assertEquals(0.0, results.getValue("Seaside").semanticScore, 0.0)
        assertTrue(results.getValue("Mountain").semanticScore > 0.0)
    }

    @Test fun `open shelf keeps eligible cards in order and fills only vacancies until reopened`() {
        val catalog = listOf(book("a"), book("b", "Жахи"), book("c", "Новела"))
        val ranker = LocalRecommendationRanker()
        val likes = listOf(signal("seed", "Новела"))
        fun shelf(ids: List<String>, hidden: Set<String> = emptySet(), signals: List<RecommendationEngine.Signal> = likes) =
            ranker.rank(catalog, signals, excludedWorkIds = hidden, topN = 2, retainedIds = ids)
                .map { it.candidate.id }
        val visible = listOf("b", "a")
        assertEquals(visible, shelf(visible))
        assertEquals(listOf("a", "c"), shelf(visible, setOf("b")))
        assertEquals(listOf("a", "c"), shelf(visible, signals = likes + signal("bad", "Жахи", weight = -1.0)))
        assertEquals("c", shelf(emptyList()).first())
    }

    @Test fun `folk tales are not capped as one author and hiding them leaves other works visible`() {
        val catalog = (1..5).map { book("story-$it", "Казка", "Казка") } + book("other")
        val ranker = LocalRecommendationRanker()
        val shown = ranker.rank(catalog, emptyList()).map { it.candidate.id }
        assertEquals(listOf("other", "story-1", "story-2", "story-3", "story-4", "story-5"), shown.sorted())
        val filtered = ranker.rank(catalog, emptyList(), excludedAuthors = setOf("Казка"))
        assertEquals(listOf("other"), filtered.map { it.candidate.id })
    }

    @Test fun `light mode explains a genre match but not a shared collection label`() {
        val result = LocalRecommendationRanker(metadataOnly = true).rank(
            listOf(book("novella", "Новела Програма ЗНО"), book("song", "Пісня Програма ЗНО")),
            listOf(signal("seed", "Новела Програма ЗНО")))
        assertEquals(listOf("novella" to "seed", "song" to ""),
            result.map { it.candidate.id to it.reasonTitle })
    }

    @Test fun `light mode ignores description-only matches and still respects explicit dislikes`() {
        val catalog = listOf(book("seed", "Новела", description = "експедиція"),
            book("noise", description = "експедиція"), book("relevant", "Новела"), book("hidden", "Жахи"))
        val likes = listOf(signal("seed", "Новела"))
        val full = LocalRecommendationRanker().rank(catalog, likes)
        assertEquals("seed", full.single { it.candidate.id == "noise" }.reasonTitle)
        val light = LocalRecommendationRanker(metadataOnly = true)
        assertTrue(light.rank(catalog, likes).any { it.candidate.id == "hidden" })
        val result = light.rank(catalog, likes + signal("bad", "Жахи", weight = -1.0))
        assertEquals(listOf("relevant" to "seed", "noise" to ""),
            result.map { it.candidate.id to it.reasonTitle })
    }

    @Test fun `cancellation propagates and a later request still returns the relevant book`() {
        val ranker = LocalRecommendationRanker()
        val catalog = listOf(book("noise", "Пісня"), book("match", "Новела"))
        val signals = listOf(signal("seed", "Новела"))
        assertThrows(java.util.concurrent.CancellationException::class.java) {
            ranker.rank(catalog, signals, checkActive = { throw java.util.concurrent.CancellationException() })
        }
        val next = ranker.rank(catalog, signals, topN = 1).single()
        assertEquals("match", next.candidate.id)
        assertEquals("seed", next.reasonTitle)
    }

    @Test fun `cancelling a replacement corpus preserves scores for a seed outside the original catalog`() {
        val original = listOf(book("море"), book("гори"))
        val replacement = listOf(book("море"), book("море шторм"))
        val signals = listOf(signal("море гори"))
        var checkpoints = 0
        LocalRecommendationRanker().rank(replacement, signals, checkActive = { checkpoints++ })
        assertTrue(checkpoints > 0)
        for (cancelAt in 1..checkpoints) {
            val ranker = LocalRecommendationRanker()
            val expected = ranker.rank(original, signals)
            var step = 0
            assertThrows(java.util.concurrent.CancellationException::class.java) {
                ranker.rank(replacement, signals, checkActive = {
                    if (++step == cancelAt) throw java.util.concurrent.CancellationException()
                })
            }
            assertEquals("checkpoint $cancelAt", expected, ranker.rank(original, signals))
        }
    }

    @Test fun `a common first name alone is not a personal match`() {
        val result = LocalRecommendationRanker().rank(
            listOf(book("Кармелюк", author = "Михайло Старицький"),
                book("Камінний хрест", "Новела", "Василь Стефаник")),
            listOf(signal("Intermezzo", "Новела", "Михайло Коцюбинський")))
        assertEquals(listOf("Камінний хрест" to "Intermezzo", "Кармелюк" to ""),
            result.map { it.candidate.title to it.reasonTitle })
    }

    @Test fun `cover updates reuse indexes but return the current first candidate for each id`() {
        val ranker = LocalRecommendationRanker()
        val signals = listOf(signal("like", "історія"), signal("avoid", "жахи", weight = -1.2))
        val first = book("one", "історія")
        val other = book("two", "поезія")
        val original = listOf(first, other)
        fun checkRank(catalog: List<RecommendationEngine.Candidate>) {
            val expected = LocalRecommendationRanker().rank(catalog, signals, nowEpochMs = 0)
            val actual = ranker.rank(catalog, signals, nowEpochMs = 0)
            assertEquals(expected, actual)
            assertEquals(catalog.first(), actual.single { it.candidate.id == catalog.first().id }.candidate)
        }
        // Equal results alone cannot tell whether we rebuilt the corpus and dislike index.
        fun indexes() = listOf("documents", "features", "negativeIndex").map { name ->
            requireNotNull(ranker.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(ranker))
        }
        checkRank(original)
        val initial = indexes()
        for (cover in listOf("a", "b", null)) {
            checkRank(listOf(first.copy(coverImageUrl = cover), other, first.copy(coverImageUrl = "ignored")))
            initial.zip(indexes()).forEach { (before, after) -> assertSame(before, after) }
        }

        for (catalog in listOf(
            first.copy(id = "new"), first.copy(title = "Назва"), first.copy(author = "Автор"),
            first.copy(genre = "поезія"), first.copy(series = "Цикл"),
            first.copy(description = "Мандрівка"), first.copy(publishedAtEpochMs = 1)
        ).map { listOf(it.copy(coverImageUrl = "new"), other) } + listOf(original.reversed(), listOf(first))) {
            val previous = indexes()
            checkRank(catalog)
            previous.zip(indexes()).forEach { (before, after) -> assertNotSame(before, after) }
            checkRank(original)
        }
    }

    @Test fun `cache keys follow single and bulk cover changes without retaining the caller list`() {
        val ranker = LocalRecommendationRanker()
        val signals = listOf(signal("like", "історія"), signal("avoid", "жахи", weight = -1.2))
        val catalog = MutableList(20) { book("book$it", "історія") }
        fun checkSnapshot() {
            val expected = LocalRecommendationRanker().rank(catalog, signals, nowEpochMs = 0)
            repeat(3) {
                assertEquals(expected, ranker.rank(catalog, signals, nowEpochMs = 0))
                // Stale covers would send every subsequent call through the copy fallback.
                for (name in listOf("indexedCandidates", "featuredCandidates")) {
                    val key = ranker.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(ranker)
                    assertEquals(name, catalog, key)
                    assertNotSame(name, catalog, key)
                }
            }
        }
        checkSnapshot()
        catalog[0] = catalog[0].copy(coverImageUrl = "one")
        checkSnapshot()
        catalog.indices.forEach { catalog[it] = catalog[it].copy(coverImageUrl = "all/$it") }
        checkSnapshot()
        catalog[0] = catalog[0].copy(genre = "жахи", coverImageUrl = null)
        checkSnapshot()
    }

    @Test fun `separate interests beat unrelated source bestseller`() {
        val result = LocalRecommendationRanker().rank(
            listOf(book("history", "історія"), book("fantasy", "фентезі"), book("cook", "кулінарія")),
            listOf(signal("h", "історія"), signal("f", "фентезі")),
            popularityByWorkId = mapOf("cook" to 1.0), topN = 2)
        assertEquals(mapOf("history" to "h", "fantasy" to "f"),
            result.associate { it.candidate.id to it.reasonTitle })
    }

    private fun suggestionsFor(vararg editions: RecommendationPersonalization.WorkBehavior) =
        LocalRecommendationRanker().rank(
            listOf(book("history", "історія"), book("horror", "жахи")),
            RecommendationPersonalization.signalsFor(editions.toList(), 0),
            popularityByWorkId = mapOf("history" to 1.0)
        ).map { it.candidate.id }

    @Test fun `explicit dislike beats completion favorite and progress`() {
        val favorite = RecommendationPersonalization.WorkBehavior("seed", "seed", genre = "жахи",
            isFavorite = true, completed = true, relistened = true, progressFraction = .9)
        assertEquals(listOf("horror", "history"), suggestionsFor(favorite))
        assertEquals(listOf("history"), suggestionsFor(favorite.copy(rating = 1)))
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
        val liked = RecommendationPersonalization.WorkBehavior("seed", "seed", genre = "жахи",
            isFavorite = true, completed = true)
        val disliked = liked.copy(isFavorite = false, completed = false, rating = 2)
        assertEquals(listOf("horror", "history"), suggestionsFor(liked))
        assertEquals(listOf("history"), suggestionsFor(liked, disliked))
        assertEquals(listOf("history"), suggestionsFor(disliked, liked))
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
        assertEquals(first.map { it.candidate.id },
            engine.rank(candidates.reversed(), emptyList(), nowEpochMs = 86_400_001).map { it.candidate.id })
        assertNotEquals(first.map { it.candidate.id }, engine.rank(candidates, emptyList(), nowEpochMs = 172_800_000).map { it.candidate.id })
        assertEquals(10, first.size)
        assertTrue(first.groupBy { it.candidate.author }.values.all { it.size <= 2 })
        assertEquals(first.size, first.distinctBy { it.candidate.series }.size)
        assertTrue(first.all { it.isExploration && it.reasonTitle.isEmpty() })
    }

    @Test fun `rare description terms retrieve relevant work and corpus updates invalidate index`() {
        val archaeology = "археолог експедиція руїни"
        val cooking = "рецепти випічка кухня"
        val seed = book("seed", description = archaeology)
        val engine = LocalRecommendationRanker()
        fun suggestion(first: String, second: String) = engine.rank(
            listOf(seed, book("one", description = first), book("two", description = second)),
            listOf(signal("seed")), topN = 1
        ).single().candidate.id
        assertEquals("one", suggestion(archaeology, cooking))
        assertEquals("two", suggestion(cooking, archaeology))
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

    @Test fun `a large historical collection cannot crowd out the listeners fairy tales`() {
        val history = (1..20).map { book("history-$it", "історія") }
        val picks = LocalRecommendationRanker().rank(history + book("story", "казка"),
            listOf(signal("war", "історія", weight = 1.5), signal("folk", "казка", weight = .9)))
        assertEquals(listOf("war", "folk"), picks.take(2).map { it.reasonTitle })
    }

    @Test fun `seen books yield to fresh matches but a small shelf stays useful`() {
        val books = (1..30).map { book("novel-$it", "роман") }
        val likes = listOf(signal("seed", "роман"))
        val ranker = LocalRecommendationRanker()
        val seen = ranker.rank(books, likes).map { it.candidate.id }.toSet()
        val next = ranker.rank(books, likes, recentlyShown = seen)
        assertEquals(10, next.size)
        assertTrue(next.none { it.candidate.id in seen })
        val small = ranker.rank(books.take(2), likes, recentlyShown = seen)
        assertEquals(setOf("novel-1", "novel-2"), small.map { it.candidate.id }.toSet())
    }
}
