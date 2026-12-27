package com.slukhayka.audiobooks.data.recommend

import java.io.File

/** Offline only. Each input row is an experiment ID, settings and one or two positive Work keys. */
fun main(args: Array<String>) {
    val books = File(args[0]).readLines().map { line ->
        val (key, title, author, genre, description) = line.split('\t', limit = 6)
        RecommendationEngine.Candidate(key, title, author, genre, description = description)
    }
    val byKey = books.associateBy { it.id }
    val start = args[2].toLong()
    val graph = requireNotNull(PrecomputedRecommendationGraph.parse(File(args[1]).readText(), start))
    require(books.all { graph.containsWork(it.id) })
    val rankers = mutableMapOf<Pair<Double?, Boolean>, LocalRecommendationRanker>()
    for (line in generateSequence(::readLine)) {
        val fields = line.split('\t')
        val (id, value, balance, cap) = fields
        val weight = if (value == "gap") null else value.toDouble()
        val balanced = balance.toBooleanStrict()
        val ranker = rankers.getOrPut(weight to balanced) {
            LocalRecommendationRanker(weight = weight, balanced = balanced)
        }
        val signals = fields.drop(4).map { key ->
            val book = byKey.getValue(key)
            RecommendationEngine.Signal(key, book.title, book.author, book.genre, weight = 1.0)
        }
        val history = mutableListOf<List<String>>()
        repeat(7) { day ->
            val now = start + day * 86_400_000L
            require(graph.isFresh(now))
            val recent = history.takeLast(3).flatten().toSet()
            fun rank(skip: Set<String>) = ranker.rank(books, signals, excludedWorkIds = skip,
                nowEpochMs = now, contentGraph = graph.takeUnless { weight == 0.0 },
                recentlyShown = recent).map { it.candidate.id }
            var keys = rank(emptySet())
            val yesterday = history.lastOrNull().orEmpty().toSet()
            if (cap.toBooleanStrict() && keys.count { it in yesterday } > 2) {
                val keep = keys.filter { it in yesterday }.take(2)
                val limited = rank(yesterday - keep.toSet())
                if (limited.size == keys.size) keys = limited
            }
            history.add(keys)
            println((listOf(id, day.toString()) + keys).joinToString("\t"))
        }
    }
}
