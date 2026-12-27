package com.slukhayka.audiobooks.data.entries

/** A known Work, independent of how many narrations or sources carry it. */
data class SeriesProgressMember(val workId: String, val position: Int?, val finished: Boolean)

data class SeriesNumberGap(val first: Int, val last: Int)

/** Counts known Works only; a numbering gap never invents a book or a publication. */
data class SeriesProgress(
    val knownWorks: Int = 0,
    val finishedWorks: Int = 0,
    val numberedParts: Set<Int> = emptySet(),
    val gaps: List<SeriesNumberGap> = emptyList()
)

fun seriesProgress(members: List<SeriesProgressMember>): SeriesProgress {
    val works = members.filter { it.workId.isNotBlank() }.groupBy { it.workId }
    val numbers = works.values.mapNotNull { editions ->
        editions.mapNotNull { it.position?.takeIf { value -> value > 0 } }.distinct().singleOrNull()
    }.toSortedSet()
    val gaps = numbers.zipWithNext().mapNotNull { (before, after) ->
        if (after.toLong() - before > 1L) SeriesNumberGap(before + 1, after - 1) else null
    }
    return SeriesProgress(works.size, works.values.count { editions -> editions.any { it.finished } }, numbers, gaps)
}
