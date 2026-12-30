package com.slukhayka.audiobooks.data.facets

import android.content.Context
import com.slukhayka.audiobooks.data.db.AudiobookDao
import com.slukhayka.audiobooks.data.db.TombstoneEntity
import com.slukhayka.audiobooks.data.metadata.SharedBookMetaStore
import com.slukhayka.audiobooks.data.metadata.SharedTombstone
import com.slukhayka.audiobooks.data.metadata.SharedTombstoneCursor
import com.slukhayka.audiobooks.data.metadata.SharedTombstonePageLimits
import com.slukhayka.audiobooks.data.metadata.TombstoneTargetKind
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Last remote tombstone page fully committed to the local tombstone machinery. */
interface SharedTombstoneSyncCursorStore {
    fun load(): SharedTombstoneCursor?
    fun save(cursor: SharedTombstoneCursor)
}

class InMemorySharedTombstoneSyncCursorStore(
    initial: SharedTombstoneCursor? = null
) : SharedTombstoneSyncCursorStore {
    private var cursor = initial

    override fun load(): SharedTombstoneCursor? = cursor

    override fun save(cursor: SharedTombstoneCursor) {
        this.cursor = cursor
    }
}

/** Durable high-water mark of the shared-tombstone lane (own prefs). */
class SharedPreferencesSharedTombstoneSyncCursorStore(context: Context) : SharedTombstoneSyncCursorStore {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    override fun load(): SharedTombstoneCursor? {
        if (!prefs.contains(KEY_PLACED_AT) || !prefs.contains(KEY_DOCUMENT_ID)) return null
        val placedAt = prefs.getLong(KEY_PLACED_AT, -1)
        val documentId = prefs.getString(KEY_DOCUMENT_ID, null).orEmpty()
        return SharedTombstoneCursor(placedAt, documentId)
            .takeIf { it.placedAt >= 0 && it.documentId.isNotBlank() }
    }

    override fun save(cursor: SharedTombstoneCursor) {
        require(cursor.placedAt >= 0 && cursor.documentId.isNotBlank())
        check(
            prefs.edit()
                .putLong(KEY_PLACED_AT, cursor.placedAt)
                .putString(KEY_DOCUMENT_ID, cursor.documentId)
                .commit()
        ) { "Shared-tombstone sync cursor was not persisted" }
    }

    companion object {
        internal const val PREFS_NAME = "shared_tombstone_sync_cursor"
        private const val KEY_PLACED_AT = "placed_at"
        private const val KEY_DOCUMENT_ID = "document_id"
    }
}

/**
 * The frozen local-write seam of one shared-tombstone page: the curator's
 * block lands in the LOCAL tombstone machinery through this writer only
 * ([FacetDeltaSync]/[LocalFacetWriter] precedent).
 */
interface TombstoneProjectionWriter {
    suspend fun apply(tombstones: List<SharedTombstone>)
}

/**
 * ADR-0035 / #607 — the consumption lane of curator Shared Tombstones: reads
 * one bounded page of the shared tombstone collection and enforces it
 * locally through the [TombstoneProjectionWriter] seam — the same lane shape
 * as [SubmissionDeltaSync] (mutex, bounded page, durable cursor,
 * degrade-never). A corrupt document is skipped by the codec before the
 * writer ever sees it; a failing store read contributes nothing.
 */
class SharedTombstoneDeltaSync(
    private val sharedStore: SharedBookMetaStore,
    private val projectionWriter: TombstoneProjectionWriter,
    private val cursorStore: SharedTombstoneSyncCursorStore
) {
    private val syncMutex = Mutex()

    data class ChainResult(
        val pagesApplied: Int,
        val tombstonesApplied: Int
    )

    sealed interface PageResult {
        data class Applied(val tombstoneCount: Int) : PageResult
        data object NoChanges : PageResult
        data object Failed : PageResult
    }

    suspend fun syncPage(pageSize: Int = SharedTombstonePageLimits.MAX_PAGE_SIZE): PageResult =
        syncMutex.withLock { syncPageLocked(pageSize) }

    private suspend fun syncPageLocked(pageSize: Int): PageResult {
        return try {
            val page = sharedStore.getSharedTombstonePage(
                cursorStore.load(),
                SharedTombstonePageLimits.bounded(pageSize)
            )
            val nextCursor = page.nextCursor ?: return PageResult.NoChanges
            if (page.tombstones.isNotEmpty()) projectionWriter.apply(page.tombstones)
            withContext(Dispatchers.IO) { cursorStore.save(nextCursor) }
            PageResult.Applied(page.tombstones.size)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            PageResult.Failed
        }
    }

    suspend fun syncAvailablePages(
        pageSize: Int = SharedTombstonePageLimits.MAX_PAGE_SIZE,
        maxPages: Int = MAX_PAGES_PER_SESSION
    ): ChainResult = syncMutex.withLock {
        var pagesApplied = 0
        var tombstonesApplied = 0
        repeat(maxPages.coerceIn(0, MAX_PAGES_PER_SESSION)) {
            when (val result = syncPageLocked(pageSize)) {
                is PageResult.Applied -> {
                    pagesApplied++
                    tombstonesApplied += result.tombstoneCount
                }

                PageResult.NoChanges,
                PageResult.Failed -> return ChainResult(pagesApplied, tombstonesApplied)
            }
        }
        return ChainResult(pagesApplied, tombstonesApplied)
    }

    private companion object {
        const val MAX_PAGES_PER_SESSION = 20
    }
}

/**
 * ADR-0035 / #607 — the LOCAL enforcement of one curator Shared Tombstone,
 * the ADR-0005 model continued onto the collective channel:
 *
 *  - the LOCAL tombstone marker (bookId = the work's local id — the same
 *    mergeKey-derived id every install derives) blocks FUTURE materialization:
 *    the #605 projection writer and every guarded catalog write refuse the
 *    tombstoned work, so a fresh install can never resurrect it;
 *  - a linked library copy keeps its sources and listening state. Without
 *    that link, WORK cleanup removes the catalog claim but preserves rows
 *    owned by another work or by a book with local tracks. An unfinished
 *    save with neither a link nor local track markers can still lose rows.
 *
 * Target scopes (the curator chooses): a WORK tombstone (by mergeKey)
 * removes the whole work's claim surface; a SOURCE tombstone (by normalized
 * URL) removes exactly that source's rows — chapters stay (they are shared
 * by the work's other sources). The work-level marker is used for both, so
 * the block is sticky across installs; the curator's SOURCE scope therefore
 * also blocks the work's future submission channel (conservative: a
 * tombstoned submission is usually the whole work's junk).
 */
class RoomTombstoneProjectionWriter(
    private val dao: AudiobookDao,
    private val writeBatchRunner: suspend (suspend () -> Unit) -> Unit
) : TombstoneProjectionWriter {

    override suspend fun apply(tombstones: List<SharedTombstone>) {
        // Do not let a library link commit between ownership lookup and deletion.
        // Release the writer between targets, even on a full page.
        tombstones.forEach { target -> writeBatchRunner { applyOne(target) } }
    }

    private suspend fun applyOne(tombstone: SharedTombstone) {
        when (tombstone.targetKind) {
            TombstoneTargetKind.WORK -> tombstoneWork(tombstone.mergeKey ?: return)
            TombstoneTargetKind.SOURCE -> tombstoneSource(tombstone.sourceUrl ?: return)
        }
    }

    private suspend fun tombstoneWork(mergeKey: String) {
        if (mergeKey.isBlank()) return
        val work = dao.findWorkByMergeKey(mergeKey)
        // Submissions use the merge key as the first Work id on a fresh install.
        dao.insertTombstone(TombstoneEntity(bookId = work?.id ?: mergeKey))
        if (work != null && !dao.hasLibraryCopy(work.id)) removeClaimRows(work.id)
    }

    private suspend fun tombstoneSource(sourceUrl: String) {
        val url = sourceUrl.trim()
        if (url.isEmpty()) return
        val source = dao.getSourceByUrl(url)
        if (source == null) {
            // Metadata-only submissions have a catalog claim but no playback Source.
            for (workId in dao.getWorkSourcesForUrlsSync(listOf(url)).map { it.workId }.distinct()) {
                dao.insertTombstone(TombstoneEntity(bookId = workId))
                if (!dao.hasLibraryCopy(workId)) dao.deleteWorkSourceForUrl(workId, url)
            }
            return
        }
        // Catalog shape: the source's bookId IS the work id; the submitter's
        // library shape: the audiobooks row's workId anchors the work.
        val book = dao.getAudiobookById(source.bookId)
        val workId = book?.workId
            ?.takeIf { it.isNotBlank() }
            ?: source.bookId
        dao.insertTombstone(TombstoneEntity(bookId = workId))
        // A real local copy owns this source — keep its rows (copy + progress
        // + files survive and stay playable). Otherwise remove the claim.
        if (book == null) {
            dao.deleteTracksForSource(source.id)
            dao.deleteSourceById(source.id)
            dao.deleteWorkSourceForUrl(workId, source.url)
        }
    }

    private suspend fun removeClaimRows(workId: String) {
        dao.deleteWorkSourcesForWork(workId)
        // The same id can name a book linked to a different Work. Its tracks,
        // sources and chapters are keyed by bookId, unlike the claim above.
        val book = dao.getAudiobookById(workId)
        if (book != null) {
            // A save can still be between the book insert and the library link.
            if (book.workId != null || dao.getTracksForBookSync(workId).any { it.isDownloaded || it.localFilePath != null }) return
        }
        // Tracks first — the track delete joins the sources table.
        dao.deleteTracksForBook(workId)
        dao.deleteSourcesForBook(workId)
        dao.deleteChaptersForBook(workId)
    }
}