package com.slukhayka.audiobooks.player

import com.slukhayka.audiobooks.data.db.ChapterEntity
import kotlin.math.ceil

/** Listening time at the selected speed. Null means the duration is not known. */
data class BookListeningTime(
    val totalSeconds: Long?,
    val remainingSeconds: Long?,
    val hasUnknownChapterDurations: Boolean
)

fun calculateBookListeningTime(
    chapters: List<ChapterEntity>,
    currentChapterIndex: Int = 0,
    currentPositionMs: Long = 0L,
    currentChapterDurationMs: Long = 0L,
    bookTotalDurationSeconds: Long = 0L,
    playbackSpeed: Float = 1f,
    expectedChapterCount: Int = chapters.size
): BookListeningTime {
    val index = currentChapterIndex.coerceAtLeast(0)
    val durations = chapters.mapIndexed { chapterIndex, chapter ->
        val measured = if (chapterIndex == index) currentChapterDurationMs / 1_000L else 0L
        maxOf(chapter.durationSeconds, measured).takeIf { it > 0L }
    }
    val completeList = chapters.isNotEmpty() && chapters.size >= expectedChapterCount
    val incomplete = !completeList || durations.any { it == null }
    val total = bookTotalDurationSeconds.takeIf { it > 0L }
        ?: durations.takeIf { !incomplete }?.sumOf { requireNotNull(it) }
    val position = currentPositionMs.coerceAtLeast(0L) / 1_000.0
    val remaining = when {
        index !in chapters.indices -> if (index == 0 && position == 0.0) total?.toDouble() else null
        total != null && durations.take(index).all { it != null } -> {
            val prefix = durations.take(index).sumOf { requireNotNull(it) }
            (total - prefix - position).coerceIn(0.0, total.toDouble())
        }
        completeList && durations.drop(index).all { it != null } -> {
            (durations.drop(index).sumOf { requireNotNull(it) } - position).coerceAtLeast(0.0)
        }
        else -> null
    }
    val speed = playbackSpeed.takeIf { it.isFinite() && it > 0f }?.toDouble() ?: 1.0
    return BookListeningTime(
        totalSeconds = total?.let { ceil(it / speed).toLong() },
        remainingSeconds = remaining?.let { ceil(it / speed).toLong() },
        hasUnknownChapterDurations = incomplete
    )
}
