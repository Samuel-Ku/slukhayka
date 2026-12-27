package com.slukhayka.audiobooks.ui.screens

import com.slukhayka.audiobooks.data.db.ChapterEntity
import com.slukhayka.audiobooks.data.db.PlaybackProgressEntity

internal data class BookDetailBookmarkPosition(
    val chapterIndex: Int,
    val chapter: ChapterEntity,
    val timestampSeconds: Long
)

internal fun bookDetailBookmarkPosition(
    bookId: String,
    chapters: List<ChapterEntity>,
    playerBookId: String?,
    playerChapterIndex: Int,
    playerPositionMs: Long,
    progress: PlaybackProgressEntity?
): BookDetailBookmarkPosition? {
    val (index, seconds) = if (playerBookId == bookId) {
        playerChapterIndex to playerPositionMs / 1_000L
    } else {
        val saved = progress?.takeIf { it.bookId == bookId } ?: return null
        saved.currentChapterIndex to saved.currentPositionSeconds
    }
    val chapter = chapters.getOrNull(index)?.takeIf { it.bookId == bookId } ?: return null
    if (seconds < 0L) return null
    return BookDetailBookmarkPosition(index, chapter, seconds)
}
