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
 * removal/refusal rules. [invalidate] keeps an explicit tombstone for the
 * same reason: a snapshot loaded while the copy was already local must stop
 * using that path when its owner removes it, even if another book still owns
 * the shared file. Bounded by the tracks of the current process.
 */
internal object LocalCopyFreshness {
    private data class Entry(val path: String? = null, val invalidated: Boolean = false)

    private val entries = ConcurrentHashMap<Pair<String, String>, Entry>()

    fun record(bookId: String, trackId: String, localFilePath: String) {
        if (bookId.isBlank() || trackId.isBlank() || localFilePath.isBlank()) return
        entries[bookId to trackId] = Entry(path = localFilePath)
    }

    fun pathFor(bookId: String, trackId: String): String? =
        entries[bookId to trackId]?.path

    fun isInvalidated(bookId: String, trackId: String): Boolean =
        entries[bookId to trackId]?.invalidated == true

    fun invalidate(bookId: String, trackId: String) {
        if (bookId.isBlank() || trackId.isBlank()) return
        entries[bookId to trackId] = Entry(invalidated = true)
    }
}
