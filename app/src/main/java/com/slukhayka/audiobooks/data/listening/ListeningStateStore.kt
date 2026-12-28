package com.slukhayka.audiobooks.data.listening

import com.slukhayka.audiobooks.data.EditionId
import com.slukhayka.audiobooks.data.db.AudiobookDao
import com.slukhayka.audiobooks.data.db.BookmarkEntity
import com.slukhayka.audiobooks.data.db.FailureCategory
import com.slukhayka.audiobooks.data.db.ListeningStatEntity
import com.slukhayka.audiobooks.data.db.PlaybackEventEntity
import com.slukhayka.audiobooks.data.db.PlaybackEventPolicy
import com.slukhayka.audiobooks.data.db.PlaybackFailureEntity
import com.slukhayka.audiobooks.data.db.PlaybackProgressEntity
import com.slukhayka.audiobooks.data.db.PlaybackSessionEntity
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import com.slukhayka.audiobooks.data.imports.ChapterOrder
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * ADR-0002 — Listening State Store: the deep module that owns every piece of
 * listening state over the shared DAO. Constructs with only the DAO; no
 * repository graph, no network, no Context.
 *
 * Owned state:
 *  - playback progress, keyed by the domain Edition (ADR-0007) — one row per
 *    rendition; switching sources mid-book keeps the position;
 *  - the last-pause marker for the smart rewind (wayfinder #25);
 *  - the durable playback-event log (spec-16, wayfinder #53): append, failure
 *    ledger, undo candidate, bucket compaction;
 *  - chapter durations discovered during playback;
 *  - book-stats back-fill (real chapter count / total duration);
 *  - the per-book preferred speed (wayfinder #26);
 *  - bookmarks (anchored to the Edition, ADR-0007);
 *  - listening-time stats.
 *
 * ADR-0007: progress/bookmarks are keyed by Edition; callers keep passing the
 * book id (one Edition per book today) and the store resolves it — the
 * sourceKey concept is gone from listening identity. New playback-event rows
 * write sourceKey = "" (the column is history).
 */
class ListeningStateStore(
    private val dao: AudiobookDao,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    /**
     * #1173 (T9) — the wall clock and the zone the measurements are written
     * with. Injectable so the night window and the 15-minute session edge are
     * table tests instead of a test that depends on when it runs.
     *
     * The zone is a PROVIDER, not a value: this store is a process-wide lazy
     * singleton, and a listener who changes the device time zone mid-process
     * must get the new day key and the new night window on the next write —
     * exactly what the per-call `SimpleDateFormat` of the old writer did.
     */
    private val now: () -> Long = System::currentTimeMillis,
    private val zone: () -> java.util.TimeZone = java.util.TimeZone::getDefault
) : ProgressMirror {

    private val progressMutationMutex = Mutex()

    // --- Progress (keyed by Edition, ADR-0007) -----------------------------

    /** The domain Edition id of a book: the stored rendition, or the
     *  deterministic fallback the import path would have created. */
    private suspend fun editionIdOf(bookId: String): String? =
        dao.getEditionForWork(bookId)?.id
            ?: dao.getAudiobookById(bookId)?.let {
                // ADR-0010: the deterministic fallback carries the rendition
                // narrator, so two narrations never share a progress row.
                EditionId.forBook(it.mergeKey ?: "", bookId, it.narrator)
            }

    fun observeProgress(bookId: String): Flow<PlaybackProgressEntity?> =
        combine(dao.getPlaybackProgress(bookId), dao.observeChapterOrderRows()) { row, orderRows ->
            val rows = orderRows.filter { it.chapter.bookId == bookId }
            val indices = ChapterOrder.displayedIndices(rows.map { it.chapter }, rows.firstOrNull()?.orderMemory)
            row?.copy(currentChapterIndex = indices?.getOrNull(row.currentChapterIndex) ?: row.currentChapterIndex)
        }

    /** Stable resume identity survives an order commit between this read and Play. */
    suspend fun getAnchoredProgress(bookId: String): AnchoredProgress? =
        dao.getPlaybackProgressSync(bookId)?.let { ChapterOrder.anchorProgress(dao, it) }

    /**
     * #1174 — the Edition a book's Listening State row names, which is also the
     * one an AUDIO Readthrough must point at (ADR-0046 §3). One formula, one
     * owner: a second copy elsewhere would let the two rows drift apart.
     */
    suspend fun editionIdFor(bookId: String): String? = editionIdOf(bookId)

    suspend fun getProgressSync(bookId: String): PlaybackProgressEntity? = getAnchoredProgress(bookId)?.progress

    /**
     * Persists the playback position of one Edition (ADR-0007). The source is
     * no longer part of the listening identity — progress belongs to the
     * rendition, so a source switch mid-book keeps the position.
     */
    suspend fun updateProgress(bookId: String, chapterIndex: Int, positionSeconds: Long) =
        saveAnchoredProgress(bookId, ChapterOrder.anchorIndex(dao, bookId, chapterIndex), positionSeconds)

    /** Capture the stable Chapter before launching an asynchronous player save. */
    suspend fun updateProgressForChapter(bookId: String, chapterId: String, positionSeconds: Long, consumedPauseAt: Long? = null) {
        val anchor = ChapterOrder.anchorIndexForChapter(dao, bookId, chapterId) ?: return
        saveAnchoredProgress(bookId, anchor, positionSeconds, consumedPauseAt)
    }

    private suspend fun saveAnchoredProgress(bookId: String, anchorIndex: Int, positionSeconds: Long, consumedPauseAt: Long? = null) =
        updateRow(bookId) { row ->
            row.copy(
                currentChapterIndex = anchorIndex,
                currentPositionSeconds = positionSeconds,
                lastListenedAt = System.currentTimeMillis(),
                lastPausedAtEpochMs = if (consumedPauseAt != null && row.lastPausedAtEpochMs == consumedPauseAt)
                    null else row.lastPausedAtEpochMs
            )
        }

    /**
     * Issue #752 — the manual «Прослухано» mark: sets the completion flag on
     * the Edition's Listening State row (ADR-0001/0010) without touching the
     * position. The flag is synced by Progress Sync like any other Listening
     * State field.
     */
    suspend fun setCompleted(bookId: String, completed: Boolean) =
        updateRow(bookId) { row -> row.copy(isCompleted = completed) }

    /**
     * Read-modify-write over the Edition's Listening State row (issue #752):
     * the row also carries completion and the per-book preferred speed
     * (ADR-0009), so a full REPLACE must never wipe the fields it does not own.
     * Creates the row when none exists yet.
     */
    private suspend fun updateRow(
        bookId: String,
        transform: (PlaybackProgressEntity) -> PlaybackProgressEntity
    ) = progressMutationMutex.withLock {
        val editionId = editionIdOf(bookId) ?: return@withLock
        val existing = dao.getPlaybackProgressSyncByEdition(editionId)
            ?: PlaybackProgressEntity(editionId = editionId, bookId = bookId)
        dao.savePlaybackProgress(transform(existing))
    }

    /** Last-pause marker for the smart rewind (wayfinder #25); null clears it. */
    suspend fun updatePausedAt(bookId: String, pausedAt: Long?) = progressMutationMutex.withLock {
        dao.updatePausedAt(bookId, pausedAt)
    }

    // --- Progress Sync (ADR-0051, spec-43 T6) --------------------------------
    // The three members below are the store's ProgressMirror face: the narrow
    // seam [ProgressSyncController] sequences over. Nothing here changes how
    // playback itself reads or writes the row.

    /** The Edition anchor of a book's Listening State — null while unknown. */
    override suspend fun editionIdForSync(bookId: String): String? = editionIdOf(bookId)

    /** The current row of one Edition — exactly what a resume would read. */
    override suspend fun progressByEdition(editionId: String): PlaybackProgressEntity? =
        dao.getPlaybackProgressSyncByEdition(editionId)

    /**
     * Applies a remote mirror into the local row (ADR-0051): position,
     * chapter, completion and speed come from the cloud; the row keeps its
     * LOCAL recency stamp and drops THIS device's pause marker — Smart Rewind
     * belongs to the pause made here, never to one imported from another
     * device.
     */
    override suspend fun applyRemoteProgressIfUnchanged(
        bookId: String,
        state: RemoteListeningState,
        expected: PlaybackProgressEntity?,
        canApply: () -> Boolean,
        nowMs: Long
    ): Boolean {
        // A resume never waits behind a pending local checkpoint. That checkpoint
        // wins, and a later explicit resume can try the cloud again.
        if (!progressMutationMutex.tryLock()) return false
        try {
            val existing = dao.getPlaybackProgressSyncByEdition(state.editionId)
            if (existing != expected || !canApply()) return false
            dao.savePlaybackProgress(PlaybackProgressEntity(
                editionId = state.editionId,
                bookId = bookId,
                currentChapterIndex = state.chapterIndex,
                currentPositionSeconds = state.positionSeconds,
                lastListenedAt = existing?.lastListenedAt ?: nowMs,
                isCompleted = state.isCompleted,
                lastPausedAtEpochMs = null,
                preferredSpeed = state.preferredSpeed
            ))
            return true
        } finally {
            progressMutationMutex.unlock()
        }
    }

    // --- Playback event log (spec-16, wayfinder #53) ------------------------
    // The state row above stays the authoritative "where am I now"; the log is
    // history for undo, future sync and listening intelligence. Every write
    // funnels through recordPlaybackEvent, which also compacts the bucket.

    /**
     * Appends one discrete transition to the log and runs the bucket's
     * compaction. [timestampMs] is injectable so tests stay free of the wall
     * clock. The player calls this from its transition points (T2); nothing
     * else here changes behaviour yet.
     */
    suspend fun recordPlaybackEvent(
        bookId: String,
        kind: String,
        chapterIndex: Int,
        positionSeconds: Long,
        sourceKey: String = "",
        fromPositionSeconds: Long? = null,
        timestampMs: Long = System.currentTimeMillis(),
        chapterId: String? = null
    ) {
        // ADR-0007: the event log is HISTORY — new rows write sourceKey = ""
        // (progress re-keyed to the Edition; the source is not part of the
        // listening identity anymore).
        val anchorIndex = if (chapterId == null) ChapterOrder.anchorIndex(dao, bookId, chapterIndex) else {
            ChapterOrder.anchorIndexForChapter(dao, bookId, chapterId) ?: return
        }
        dao.insertPlaybackEvent(
            PlaybackEventEntity(
                bookId = bookId,
                sourceKey = "",
                kind = kind,
                chapterIndex = anchorIndex,
                positionSeconds = positionSeconds,
                fromPositionSeconds = fromPositionSeconds,
                timestamp = timestampMs,
                deviceId = ""
            )
        )
        compactPlaybackEvents(bookId, sourceKey = "", nowMs = timestampMs)
    }

    /**
     * The undo candidate for (book, source): the latest SEEK / SOURCE_SWITCH
     * event whose jump met the threshold (pure policy). Null when there is
     * nothing undoable — the caller shows no «Повернутися» offer.
     */
    suspend fun lastUndoCandidate(bookId: String, sourceKey: String = ""): PlaybackEventEntity? =
        lastAnchoredUndoCandidate(bookId, sourceKey)?.event

    suspend fun lastAnchoredUndoCandidate(bookId: String, sourceKey: String = ""): AnchoredPlaybackEvent? {
        val latest = dao.getLatestUndoCandidate(bookId, sourceKey)?.takeIf(PlaybackEventPolicy::isUndoCandidate) ?: return null
        val anchor = ChapterOrder.resolveAnchor(dao, bookId, latest.chapterIndex)
        return AnchoredPlaybackEvent(latest.copy(chapterIndex = anchor.displayedIndex), anchor.chapterId)
    }

    /**
     * Prunes one (book, source) bucket to the policy: newest [cap] events
     * kept, stale undo candidates dropped. The state row is never touched.
     */
    suspend fun compactPlaybackEvents(bookId: String, sourceKey: String = "", nowMs: Long = System.currentTimeMillis()) {
        val events = dao.getPlaybackEventsForBookSource(bookId, sourceKey)
        val prune = PlaybackEventPolicy.pruneIds(events, nowMs = nowMs)
        if (prune.isNotEmpty()) dao.deletePlaybackEvents(prune)
    }

    /**
     * Appends one row to the durable playback-failure ledger (wayfinder #52).
     * Called from the player's failure path; write failures here are logged,
     * never thrown back into playback.
     */
    suspend fun recordPlaybackFailure(
        bookId: String,
        chapterIndex: Int,
        errorCodeName: String,
        streamUrl: String,
        audioEngineMode: String
    ) = withContext(ioDispatcher) {
        dao.insertPlaybackFailure(
            PlaybackFailureEntity(
                timestamp = System.currentTimeMillis(),
                bookId = bookId,
                chapterIndex = chapterIndex,
                errorCodeName = errorCodeName,
                streamUrl = streamUrl,
                audioEngineMode = audioEngineMode,
                // wayfinder #61 Q1: the coarse diagnosability bucket, derived
                // from the error code by a pure function (stage-2 S1).
                category = FailureCategory.fromErrorCodeName(errorCodeName)
            )
        )
    }

    // --- Per-book playback facts -------------------------------------------

    /**
     * Per-book preferred playback speed (wayfinder #26); null clears the
     * preference. ADR-0009: the preference lives on the Listening State row
     * (`playback_progress`, keyed by the Edition) — not on the book row.
     */
    suspend fun setPreferredSpeed(bookId: String, speed: Float?) = progressMutationMutex.withLock {
        dao.updatePreferredSpeed(bookId, speed)
    }

    /** Real chapter duration discovered during playback (replaces unknown 0). */
    suspend fun updateChapterDuration(chapterId: String, durationSeconds: Long) =
        dao.updateChapterDuration(chapterId, durationSeconds)

    /** Real chapter count / total duration once the book's chapters are known. */
    suspend fun updateBookStats(bookId: String, totalChapters: Int, totalDurationSeconds: Long) =
        dao.updateBookStats(bookId, totalChapters, totalDurationSeconds)

    // --- Bookmarks (anchored to the Edition, ADR-0007) ---------------------

    fun observeBookmarks(bookId: String): Flow<List<BookmarkEntity>> =
        combine(dao.getBookmarksForBook(bookId), dao.observeChapterOrderRows()) { rows, orderRows ->
            val bookRows = orderRows.filter { it.chapter.bookId == bookId }
            val indices = ChapterOrder.displayedIndices(bookRows.map { it.chapter }, bookRows.firstOrNull()?.orderMemory)
            rows.map { it.copy(chapterIndex = indices?.getOrNull(it.chapterIndex) ?: it.chapterIndex) }
        }

    /** Resolve the stored anchor, rather than a possibly stale display row from the UI. */
    suspend fun chapterIdForBookmark(bookmark: BookmarkEntity): String? {
        val stored = dao.getBookmarkById(bookmark.id)?.takeIf { it.bookId == bookmark.bookId } ?: return null
        val rows = dao.getChapterOrderRows(stored.bookId)
        return ChapterOrder.originalIds(rows.map { it.chapter }, rows.firstOrNull()?.orderMemory)?.getOrNull(stored.chapterIndex)
    }

    /** Inserts a bookmark, filling the Edition anchor when the caller didn't. */
    suspend fun addBookmark(bookmark: BookmarkEntity, chapterId: String? = null) {
        val editionId = bookmark.editionId ?: editionIdOf(bookmark.bookId)
        val anchorIndex = if (chapterId == null) {
            ChapterOrder.anchorIndex(dao, bookmark.bookId, bookmark.chapterIndex)
        } else {
            ChapterOrder.anchorIndexForChapter(dao, bookmark.bookId, chapterId) ?: return
        }
        dao.insertBookmark(bookmark.copy(editionId = editionId, chapterIndex = anchorIndex))
    }

    suspend fun deleteBookmark(bookmarkId: Long) = dao.deleteBookmark(bookmarkId)

    // --- Listening-time stats ----------------------------------------------

    fun getAllListeningStats(): Flow<List<ListeningStatEntity>> = dao.getAllListeningStats()

    /**
     * The session currently open for the recorder, or null when the next
     * interval starts a new one. In-memory on purpose: a process that dies
     * leaves the row closed at its last observed tick, so a restart begins a
     * new session instead of guessing how long the silence lasted.
     */
    private data class OpenSession(
        val id: Long,
        val bookId: String?,
        val startedAt: Long,
        val endedAt: Long,
        val verifiedMillis: Long,
        val offlineMillis: Long,
        val castMillis: Long
    )

    @Volatile
    private var openSession: OpenSession? = null

    /**
     * Actual wall listening time, transactionally preserved below millisecond
     * boundaries — and, since #1173 (T9), the ONE place that writes the
     * measurements: the day row (verified / offline / cast / night), the
     * session the interval belongs to and, through the app-owned recorder, the
     * durable counters.
     *
     * The write happens at the moment the observation reaches the store, so
     * both the day row and the night window use this instant: a tick written
     * at 00:10 belongs to that day and is night, a tick written at 23:59 is
     * neither (ADR-0014 — the tick counts where it was observed).
     */
    suspend fun recordActualListeningTime(observation: ListeningObservation) {
        when (observation) {
            is ListeningObservation.Played -> {
                if (observation.millis <= 0L) return
                withContext(ioDispatcher) { persistPlayed(observation, atEpochMs = now()) }
            }
            // The row already ends at the last observed tick; only the NEXT
            // interval has to know that this session is over.
            ListeningObservation.Stopped -> openSession = null
        }
    }

    /** Legacy seconds-only path (pre-v51 counter); the verified writer is above. */
    suspend fun recordListeningTime(seconds: Long) {
        if (seconds <= 0) return
        val dateIso = dayIso(now())
        withContext(ioDispatcher) {
            val current = dao.getListeningStatForDate(dateIso)
            val updatedSeconds = (current?.listenedSeconds ?: 0L) + seconds
            dao.saveListeningStat((current ?: ListeningStatEntity(dateIso)).copy(listenedSeconds = updatedSeconds))
        }
    }

    /**
     * One interval into one atomic write. The interval's start is its own
     * observed edge — the moment of the tick minus the wall time it measured —
     * so the pause between two intervals is silence nobody played in, not an
     * estimate.
     *
     * The recorder is the single writer (ADR-0060), which is what makes the
     * read-modify-write of [openSession] safe.
     */
    private suspend fun persistPlayed(played: ListeningObservation.Played, atEpochMs: Long) {
        val startedAt = atEpochMs - played.millis
        val open = openSession
        val continues = open != null && PlaybackSessionPolicy.continuesSession(
            previousBookId = open.bookId,
            previousEndedAt = open.endedAt,
            bookId = played.bookId,
            startedAt = startedAt
        )
        val previous = open?.takeIf { continues }
        val session = PlaybackSessionEntity(
            startedAt = previous?.startedAt ?: startedAt,
            endedAt = atEpochMs,
            verifiedMillis = (previous?.verifiedMillis ?: 0L) + played.millis,
            offlineMillis = (previous?.offlineMillis ?: 0L) + if (played.offline) played.millis else 0L,
            castMillis = (previous?.castMillis ?: 0L) + if (played.cast) played.millis else 0L
        )
        val id = dao.addVerifiedListeningTime(
            dateIso = dayIso(atEpochMs),
            millis = played.millis,
            offlineMillis = if (played.offline) played.millis else 0L,
            castMillis = if (played.cast) played.millis else 0L,
            nightMillis = if (NightWindow.contains(atEpochMs, zone())) played.millis else 0L,
            session = session,
            openSessionId = previous?.id
        ) ?: return
        openSession = OpenSession(
            id = id,
            bookId = played.bookId,
            startedAt = session.startedAt,
            endedAt = session.endedAt,
            verifiedMillis = session.verifiedMillis,
            offlineMillis = session.offlineMillis,
            castMillis = session.castMillis
        )
    }

    /** The local day of an instant, in the store's zone — the day row's key. */
    private fun dayIso(atEpochMs: Long): String =
        java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.getDefault())
            .apply { timeZone = zone() }
            .format(java.util.Date(atEpochMs))
}
