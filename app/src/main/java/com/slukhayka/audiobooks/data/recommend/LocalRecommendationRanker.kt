package com.slukhayka.audiobooks.data.recommend

import java.lang.ref.WeakReference
import kotlin.math.ln
import kotlin.math.sqrt

/** Local, sparse content retrieval. No native model, network, or persistent vector cache.
 * While active, the corpus index survives feedback changes. Idle screens can release it.
 * Explicit dislikes are vetoes. Each positive interest competes independently so a
 * listener who likes both history and fantasy does not get their averaged midpoint.
 */
class LocalRecommendationRanker(private val metadataOnly: Boolean = false) {
    private var indexedCandidates = emptyList<RecommendationEngine.Candidate>()
    private var featuredCandidates = emptyList<RecommendationEngine.Candidate>()
    private var features = emptyMap<String, RecommendationFeatures>()
    private var documents = emptyMap<String, Map<String, Double>>()
    private var inverseFrequency = emptyMap<String, Double>()

    private var negativeSignals = emptyList<RecommendationEngine.Signal>()
    private var negativeFeatures: Map<String, RecommendationFeatures>? = null
    private var negativeHadGraph = false
    private var negativeGraph = WeakReference<PrecomputedRecommendationGraph>(null)
    private var negativeIndex: NegativeRecommendationIndex? = null

    @Synchronized
    internal fun clearPersonalization() {
        clearNegativeCache()
        documents = emptyMap()
        inverseFrequency = emptyMap()
        indexedCandidates = emptyList()
        features = emptyMap()
        featuredCandidates = emptyList()
    }

    private fun clearNegativeCache() {
        negativeSignals = emptyList()
        negativeFeatures = null
        negativeHadGraph = false
        negativeGraph.clear()
        negativeIndex = null
    }

    @Synchronized
    fun rank(
        candidates: List<RecommendationEngine.Candidate>,
        signals: List<RecommendationEngine.Signal>,
        excludedWorkIds: Set<String> = emptySet(),
        excludedAuthors: Set<String> = emptySet(),
        popularityByWorkId: Map<String, Double> = emptyMap(),
        sourceLabelsByWorkId: Map<String, String> = emptyMap(),
        nowEpochMs: Long = System.currentTimeMillis(),
        topN: Int = 10,
        contentGraph: PrecomputedRecommendationGraph? = null,
        recentlyShown: Set<String> = emptySet(),
        retainedIds: List<String> = emptyList(),
        checkActive: () -> Unit = {}
    ): List<RecommendationEngine.Recommendation> {
        if (topN <= 0) return emptyList()
        // distinctBy creates a private snapshot, safe to retain as both cache keys.
        val catalog = candidates.distinctBy { it.id }
        val graph = contentGraph?.takeIf { !metadataOnly && it.isFresh(nowEpochMs) }
        val hidden = excludedAuthors.map(::key).toSet()
        val ordered = RecommendationPersonalization.resolveSignals(signals)
            .sortedWith(compareByDescending<RecommendationEngine.Signal> { kotlin.math.abs(it.weight) }
            .thenBy { it.id })
        val positive = ordered.filter { it.weight > 0 }.take(64)
        val negative = ordered.filter { it.weight < 0 }
        val active = positive + negative
        // A sparse graph lists only the closest neighbours. Missing pairs can still match locally.
        val needsText = !metadataOnly && active.isNotEmpty()
        if (needsText) index(catalog, checkActive) else {
            documents = emptyMap()
            inverseFrequency = emptyMap()
            indexedCandidates = emptyList()
        }
        if (catalog != featuredCandidates) {
            if (!sameRankingInputs(catalog, featuredCandidates)) {
                features = catalog.associate {
                    checkActive()
                    it.id to metadata(it.author, it.series, it.genre)
                }
            }
            featuredCandidates = catalog
        }
        val knownSignalIds = signals.mapTo(HashSet()) { it.id }
        val signalVectors = if (needsText) active.associate {
            it.id to (documents[it.id] ?: vector(tokens(it.title + " " + it.genre)))
        } else emptyMap()
        val signalFeatures = active.associate { it.id to metadata(it.author, it.series, it.genre) }
        fun similarity(candidate: RecommendationEngine.Candidate, signal: RecommendationEngine.Signal): Double {
            val text = sparseRecommendationDot(documents[candidate.id].orEmpty(), signalVectors[signal.id].orEmpty())
            // The public model only fills gaps. At half weight it can contribute at most
            // as much as an exact author match. A known dislike retains its full veto.
            val content = if (text > 0) text else .5 * (graph?.similarity(candidate.id, signal.id) ?: 0.0)
            return (.5 * content + features.getValue(candidate.id).affinity(signalFeatures.getValue(signal.id)))
                .coerceIn(0.0, 1.0)
        }
        if (negative.isEmpty()) clearNegativeCache() else if (negative != negativeSignals ||
            features !== negativeFeatures || (graph != null) != negativeHadGraph || graph !== negativeGraph.get()) {
            negativeSignals = negative.toList()
            negativeFeatures = features
            negativeHadGraph = graph != null
            negativeGraph = WeakReference<PrecomputedRecommendationGraph>(graph)
            negativeIndex = NegativeRecommendationIndex(negative, signalFeatures, features, graph, signalVectors)
        }
        val day = nowEpochMs / 86_400_000L
        val interest = mutableMapOf<String, String>()
        val scored = catalog.asSequence()
            .filter { it.id !in excludedWorkIds && (hidden.isEmpty() || key(it.author) !in hidden) }
            .filter { it.id !in knownSignalIds }
            .mapNotNull { candidate ->
                checkActive()
                var best: RecommendationEngine.Signal? = null
                var affinity = 0.0
                for (signal in positive) {
                    val match = similarity(candidate, signal) * signal.weight.coerceAtMost(1.5)
                    if (best == null || match > affinity) {
                        best = signal
                        affinity = match
                    }
                }
                val aversion = negativeIndex?.aversion(candidate.id, features.getValue(candidate.id),
                    documents[candidate.id].orEmpty(), affinity) ?: 0.0
                // A source's top must not override a listener's explicit dislike.
                if (aversion > 0 && aversion >= affinity) return@mapNotNull null
                val popularity = (popularityByWorkId[candidate.id] ?: 0.0).coerceIn(0.0, 1.0)
                if (affinity > 0) interest[candidate.id] = best!!.id
                val novelty = if (candidate.id in recentlyShown) .90 else 1.0
                val score = (affinity - aversion + .1 * popularity) * novelty
                RecommendationEngine.Recommendation(candidate, score,
                    reasonTitle = if (affinity > 0) best?.title.orEmpty() else "",
                    semanticScore = affinity - aversion,
                    isExploration = affinity <= 0,
                    sourceLabel = if (affinity <= 0) sourceLabelsByWorkId[candidate.id] else null)
            }.toList()
        val personal = scored.filter { it.semanticScore > 0 }
            .sortedWith(compareByDescending<RecommendationEngine.Recommendation> { it.score }.thenBy { it.candidate.id })
        val selected = mutableListOf<RecommendationEngine.Recommendation>()
        val authors = mutableMapOf<String, Int>()
        val series = mutableSetOf<String>()
        val ids = mutableSetOf<String>()
        fun add(item: RecommendationEngine.Recommendation, explore: Boolean): Boolean {
            val author = features.getValue(item.candidate.id).author
            val cycle = features.getValue(item.candidate.id).series
            if (item.candidate.id in ids || author.isNotEmpty() && authors.getOrDefault(author, 0) >= 2 ||
                cycle.isNotEmpty() && cycle in series) return false
            selected += item.copy(isExploration = explore)
            ids += item.candidate.id
            if (author.isNotEmpty()) authors[author] = authors.getOrDefault(author, 0) + 1
            if (cycle.isNotEmpty()) series += cycle
            return true
        }
        val personalSlots = (topN - minOf(2, topN / 3)).coerceAtLeast(0)
        // Give each matching interest its strongest eligible representative,
        // then fill the remaining places by relevance.
        val represented = mutableSetOf<String>()
        // Keep only still-eligible cards in place while the shelf is open.
        if (retainedIds.isNotEmpty()) {
            val eligible = scored.associateBy { it.candidate.id }
            for (id in retainedIds) {
                if (selected.size >= topN) break
                val item = eligible[id] ?: continue
                if (add(item, item.isExploration)) interest[id]?.let(represented::add)
            }
        }
        for (item in personal) {
            if (selected.size >= personalSlots) break
            val seed = interest.getValue(item.candidate.id)
            if (seed !in represented && add(item, false)) represented += seed
        }
        for (item in personal) {
            if (selected.size >= personalSlots) break
            add(item, false)
        }
        if (selected.size >= topN) return selected
        // Rotate related discoveries first. Without personal evidence, prefer
        // the sources' measured popularity; rotate ties, not the listener's taste.
        // Compute each daily key once instead of folding long Work IDs per comparison.
        val discovery = scored.asSequence().filter { it.candidate.id !in ids }
            .map { Discovery(it, rotationKey(it.candidate.id, day)) }
            .sortedWith(compareByDescending<Discovery> { it.recommendation.semanticScore > 0.0 }
                .thenBy { it.recommendation.candidate.id in recentlyShown }
                .thenByDescending { if (it.recommendation.semanticScore > 0.0) 0.0 else it.recommendation.score }
                .thenBy { it.order }.thenBy { it.recommendation.candidate.id })
        for (entry in discovery) {
            if (selected.size >= topN) break
            add(entry.recommendation, true)
        }
        return selected
    }

    // Covers belong to the current result. Keep data-class equality for every other field,
    // including future ones, and only allocate a copy where a cover actually changed.
    private fun sameRankingInputs(
        current: List<RecommendationEngine.Candidate>,
        cached: List<RecommendationEngine.Candidate>
    ): Boolean = current.size == cached.size && current.indices.all { i ->
        val book = current[i]
        val previous = cached[i]
        if (book.coverImageUrl == previous.coverImageUrl) book == previous
        else book.copy(coverImageUrl = previous.coverImageUrl) == previous
    }

    private fun index(candidates: List<RecommendationEngine.Candidate>, checkActive: () -> Unit) {
        if (candidates == indexedCandidates) return
        if (sameRankingInputs(candidates, indexedCandidates)) {
            indexedCandidates = candidates
            return
        }
        // Full author and series already have their own affinity. A shared
        // first name must not make two unrelated books a lexical match.
        val corpus = candidates.associate {
            checkActive()
            it.id to tokens(BookRecommendationText.build(
                it.title, author = "", genres = it.genre, effectiveDescription = it.description,
                recordingAuthor = it.author
            ))
        }
        val counts = mutableMapOf<String, Int>()
        corpus.values.forEach { words ->
            checkActive()
            words.keys.forEach { counts[it] = counts.getOrDefault(it, 0) + 1 }
        }
        val frequencies = counts.mapValues { (_, count) -> ln((corpus.size + 1.0) / (count + 1.0)) + 1.0 }
        val vectors = corpus.mapValues { (_, words) ->
            checkActive()
            vector(words, frequencies)
        }
        // Cancellation must leave the previous corpus and its signal weights together.
        inverseFrequency = frequencies
        documents = vectors
        indexedCandidates = candidates
    }

    private fun vector(words: Map<String, Int>, frequencies: Map<String, Double> = inverseFrequency): Map<String, Double> {
        val weighted = words.mapValues { (word, count) -> (1.0 + ln(count.toDouble())) * (frequencies[word] ?: 1.0) }
        val norm = sqrt(weighted.values.sumOf { it * it })
        return if (norm == 0.0) emptyMap() else weighted.mapValues { it.value / norm }
    }

    private fun metadata(author: String, series: String, genre: String): RecommendationFeatures {
        // Sluhay exports a category as the author of folk tales. Preserve the
        // original identity for hiding, but do not cap them as one author.
        val writer = key(author).takeUnless { it == "казка" }.orEmpty()
        // Collection labels can help text retrieval, but are not genre matches.
        val genres = tokens(COLLECTION_LABELS.replace(genre, " ")).keys
        return RecommendationFeatures(writer, key(series), genres)
    }

    private fun tokens(text: String): Map<String, Int> = WORD.findAll(key(text).take(2_000))
        .map { it.value }.filter { it.length > 2 && it !in STOP }.take(200)
        .groupingBy { it }.eachCount()

    private data class Discovery(val recommendation: RecommendationEngine.Recommendation, val order: Long)
    private fun key(value: String) = RecommendationPersonalization.identityKey(value)
    private fun rotationKey(id: String, day: Long): Long {
        var hash = id.fold(1125899906842597L xor day) { acc, c -> acc * 31 + c.code }
        hash = (hash xor (hash ushr 33)) * -49064778989728563L
        return hash xor (hash ushr 33)
    }
    private companion object {
        val COLLECTION_LABELS = Regex(
            """(?<![\p{L}\p{N}])(?:програма\s+зно|слухай\s+[хx]\s+projector|суспільне\s+казки|вірші\s+від\s+кварталу)(?![\p{L}\p{N}])""", RegexOption.IGNORE_CASE
        )
        val WORD = Regex("[\\p{L}\\p{N}]+")
        val STOP = setOf("аудіокнига", "слухати", "онлайн", "книга", "книги", "для", "про", "що", "the", "and", "with")
    }
}
