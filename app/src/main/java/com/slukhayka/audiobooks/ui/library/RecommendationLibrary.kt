package com.slukhayka.audiobooks.ui.library

import com.slukhayka.audiobooks.data.db.WorkFacts
import com.slukhayka.audiobooks.data.recommend.RecommendationPersonalization.WorkBehavior
import com.slukhayka.audiobooks.ui.reviewWorkIdFor

internal fun LibraryBook.recommendationBehavior(
    facts: Map<String, WorkFacts>,
    ratings: Map<String, Int>
): WorkBehavior {
    val reviewId = reviewWorkIdFor(book.id, book.workId)
    val key = book.mergeKey.ifBlank { reviewId }
    return WorkBehavior(
        workId = key,
        title = book.title,
        author = book.author,
        genre = facts[key]?.genre?.takeIf { it.isNotBlank() } ?: book.genre,
        series = book.seriesTitle.orEmpty(),
        isFavorite = book.isFavorite,
        rating = ratings[reviewId],
        progressFraction = percent.toDouble(),
        progressRecordedAt = progress?.lastListenedAt,
        completed = isCompleted
    )
}

/** A save alone is not a start. One started edition excludes the entire Work. */
internal fun List<LibraryBook>.excludedRecommendationIds(
    refusedOnly: Set<String> = emptySet()
): MutableSet<String> {
    val excluded = refusedOnly.toMutableSet()
    // A readable edition survives refusal of its online source. A start on
    // any edition still wins, regardless of iteration order.
    if (excluded.isNotEmpty()) for (entry in this) {
        if (entry.hasReadableLocalCopy) {
            excluded.remove(entry.book.mergeKey.ifBlank { entry.book.workId.orEmpty().ifBlank { entry.book.id } })
        }
    }
    for (entry in this) {
        if (entry.isNew && !entry.isCompleted) continue
        excluded.add(entry.book.id)
        entry.book.workId?.takeIf { it.isNotBlank() }?.let(excluded::add)
        entry.book.mergeKey.takeIf { it.isNotBlank() }?.let(excluded::add)
    }
    return excluded
}
