package com.slukhayka.audiobooks.data.downloads

import java.util.concurrent.ConcurrentHashMap

/**
 * #2062 — process-local notification that a Source track gained a playable
 * local copy after the player loaded its chapter→track queue.
 *
 * The durable truth stays in Room (`source_tracks.localFilePath`), which a
 * fresh reopen reads. The player's in-memory queue is a snapshot taken at
 * load time; without this hint a chapter that finishes auto-downloading while
 * the book is open keeps its queued remote URL until the book is reopened.
 * Entries are keyed by book and track, and the player still proves the file
 * ready before using it, so a stale path or removal cannot beat the DB's
 * removal/refusal rules. Bounded by the tracks of the current process.
 */
internal object LocalCopyFreshness {
    private val paths = ConcurrentHashMap<Pair<String, String>, String>()

    fun record(bookId: String, trackId: String, localFilePath: String) {
        if (bookId.isBlank() || trackId.isBlank() || localFilePath.isBlank()) return
        paths[bookId to trackId] = localFilePath
    }

    fun pathFor(bookId: String, trackId: String): String? =
        paths[bookId to trackId]

    fun clear(bookId: String, trackId: String) {
        paths.remove(bookId to trackId)
    }
}
