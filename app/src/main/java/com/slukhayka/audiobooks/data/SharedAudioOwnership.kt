package com.slukhayka.audiobooks.data

import com.slukhayka.audiobooks.data.db.AudiobookDao
import com.slukhayka.audiobooks.data.db.SourceTrackEntity
import java.io.File
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

// A file can cross book, DAO wrapper and downloader boundaries. Acquire before
// Room writes, never from a Room transaction or around a network request.
internal val sharedAudioOwnership = Mutex()

/** The candidate was selected before the lock and may have lost its last owner. */
internal suspend fun AudiobookDao.adoptSharedAudio(
    track: SourceTrackEntity,
    candidate: SourceTrackEntity,
    releasePrevious: Boolean = false,
    afterCommit: (String) -> Unit = {},
    beforeCommit: suspend () -> Unit
): Boolean = sharedAudioOwnership.withLock {
    val path = candidate.localFilePath ?: return@withLock false
    if (candidate.id == track.id || !candidate.isDownloaded || getTrackById(candidate.id) != candidate) {
        return@withLock false
    }
    val current = getTrackById(track.id) ?: return@withLock false
    if (current.sourceId != track.sourceId || current.url != track.url || (releasePrevious && current != track)) {
        return@withLock false
    }
    val file = File(path)
    if (!file.isFile || !file.canRead() || file.length() <= 100L) return@withLock false
    beforeCommit()
    updateTrackDownloadState(track.id, true, path)
    // Publish while still inside the ownership lock so removal cannot clear
    // Room and the in-memory hint between the commit and this notification.
    afterCommit(path)
    val previous = track.localFilePath
    if (releasePrevious && previous != null && previous != path && getTracksByFilePath(previous).isEmpty()) {
        File(previous).delete()
    }
    true
}
