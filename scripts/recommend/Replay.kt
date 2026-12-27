package com.slukhayka.audiobooks.data.recommend

import java.io.File

/** Offline only. Input on stdin contains just seed keys, never the expected neighbours. */
fun main(args: Array<String>) {
    val books = File(args[0]).readLines().map { line ->
        val (key, title, author, genre, description) = line.split('\t', limit = 6)
        RecommendationEngine.Candidate(key, title, author, genre, description = description)
    }
    val byKey = books.associateBy { it.id }
    require(byKey.size == books.size)
    val start = args[2].toLong()
    val graph = requireNotNull(PrecomputedRecommendationGraph.parse(File(args[1]).readText(), start))
    require(books.all { graph.containsWork(it.id) })
    val seeds = generateSequence(::readLine).map { byKey.getValue(it) }.toList()
    for (mode in listOf("light", "local", "hybrid")) {
        val ranker = LocalRecommendationRanker(metadataOnly = mode == "light")
        val model = graph.takeIf { mode == "hybrid" }
        for (seed in seeds) {
            val signal = RecommendationEngine.Signal(seed.id, seed.title, seed.author, seed.genre, weight = 1.0)
            val history = mutableListOf<List<String>>()
            repeat(7) { day ->
                val now = start + day * 86_400_000L
                require(model == null || model.isFresh(now))
                val keys = ranker.rank(books, listOf(signal), nowEpochMs = now, contentGraph = model,
                    recentlyShown = history.takeLast(3).flatten().toSet()).map { it.candidate.id }
                history.add(keys)
                println((listOf(mode, seed.id, day.toString()) + keys).joinToString("\t"))
            }
        }
    }
}
