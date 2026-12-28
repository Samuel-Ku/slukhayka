package com.slukhayka.audiobooks.data.collective

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * #527 / ADR-0028 — the transport seam of the SHARED collective-block lane.
 * It speaks the pure [CollectiveFeedBlock] contract, so the delta logic is
 * unit-testable without Firebase and the Firestore adapter stays thin. Every
 * method is best-effort: a miss, a failure or a corrupt document contributes
 * nothing and never throws.
 */
interface CollectiveBlockStore {

    /** Publishes one observed block; a rejected/invalid block is a no-op. */
    suspend fun putBlock(block: CollectiveFeedBlock) = Unit

    /** Bounded page in stable document-id order; revisions are local to each block. */
    suspend fun getBlocksPage(after: CollectiveBlockCursor?, limit: Int): CollectiveBlockPage =
        CollectiveBlockPage(emptyList(), null)

    /** #1238 — one shared row by identity, for a follower awaiting the owner's result. */
    suspend fun getBlock(blockKey: String): CollectiveFeedBlock? = null
}

/** The last shared block page fully mirrored locally. */
interface CollectiveBlockSyncCursorStore {
    fun load(): CollectiveBlockCursor?
    fun save(cursor: CollectiveBlockCursor?)
}

class InMemoryCollectiveBlockSyncCursorStore(
    initial: CollectiveBlockCursor? = null
) : CollectiveBlockSyncCursorStore {
    private var cursor = initial

    override fun load(): CollectiveBlockCursor? = cursor

    override fun save(cursor: CollectiveBlockCursor?) {
        this.cursor = cursor
    }
}

/**
 * Durable position in a repeated document-id scan. The revision is retained
 * for compatibility with existing cursors, not used as a global high-water mark.
 * Old fetched_at-only cursors start at the beginning.
 */
class SharedPreferencesCollectiveBlockSyncCursorStore(context: Context) : CollectiveBlockSyncCursorStore {
    private val prefs = context.applicationContext
        .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    override fun load(): CollectiveBlockCursor? {
        if (!prefs.contains(KEY_REVISION) || !prefs.contains(KEY_DOCUMENT_ID)) return null
        val revision = prefs.getLong(KEY_REVISION, -1L)
        val documentId = prefs.getString(KEY_DOCUMENT_ID, null).orEmpty()
        if (revision < 0L || documentId.isBlank()) return null
        return CollectiveBlockCursor(revision, documentId)
    }

    override fun save(cursor: CollectiveBlockCursor?) {
        if (cursor == null) {
            check(prefs.edit().remove(KEY_REVISION).remove(KEY_DOCUMENT_ID).commit()) {
                "Collective block scan cursor was not cleared"
            }
            return
        }
        require(cursor.revision >= 0L && cursor.documentId.isNotBlank())
        check(
            prefs.edit()
                .putLong(KEY_REVISION, cursor.revision)
                .putString(KEY_DOCUMENT_ID, cursor.documentId)
                .remove(KEY_LEGACY_FETCHED_AT)
                .commit()
        ) { "Collective block sync cursor was not persisted" }
    }

    companion object {
        internal const val PREFS_NAME = "collective_block_sync_cursor"
        private const val KEY_REVISION = "revision"
        private const val KEY_DOCUMENT_ID = "document_id"
        private const val KEY_LEGACY_FETCHED_AT = "fetched_at"
    }
}

/**
 * #527/#1238 — mirrors the blocks other installs observed into this install's
 * local snapshot store, so «Огляд» shows a genre/new-arrivals block WITHOUT
 * repeating the genre or catalogue request.
 *
 * Each publication increments only its own block revision. Scan by immutable
 * document id and rewind after a confirmed end, so updates and new ids behind
 * the cursor are reconsidered on the next sweep. This is bounded reconciliation,
 * not a globally ordered delta log. Revisions still prevent stale activation.
 * A failed read never confirms the end or clears the durable position.
 */
class CollectiveBlockSync(
    private val store: CollectiveBlockStore?,
    private val local: CollectiveFeedBlockStore,
    private val cursorStore: CollectiveBlockSyncCursorStore,
    private val maxPages: Int = DEFAULT_MAX_PAGES
) {

    /** @return how many remote blocks this pass actually mirrored. */
    suspend fun syncOnce(pageSize: Int = DEFAULT_PAGE_SIZE): Int = withContext(Dispatchers.IO) {
        val store = store ?: return@withContext 0
        val bounded = CollectivePageLimits.bounded(pageSize)
        if (bounded <= 0) return@withContext 0
        var cursor = cursorStore.load()
        var applied = 0
        var pages = 0
        while (pages < maxPages.coerceAtLeast(1)) {
            currentCoroutineContext().ensureActive()
            val page = try {
                store.getBlocksPage(cursor, bounded)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                return@withContext applied
            }
            currentCoroutineContext().ensureActive()
            if (page.blocks.isEmpty() && page.nextCursor == null) {
                if (page.endReached) cursorStore.save(null)
                return@withContext applied
            }
            if (cursor != null && page.nextCursor == cursor) return@withContext applied
            for (block in page.blocks) {
                currentCoroutineContext().ensureActive()
                val mirrored = try {
                    val existing = local.active(block.blockKey)
                    block.cards.isNotEmpty() && block.isNewerThan(existing) && local.activate(block)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    return@withContext applied
                }
                if (mirrored) applied++
            }
            currentCoroutineContext().ensureActive()
            if (page.endReached) {
                cursorStore.save(null)
                return@withContext applied
            }
            val next = page.nextCursor ?: return@withContext applied
            cursorStore.save(next)
            cursor = next
            pages++
        }
        applied
    }

    companion object {
        const val DEFAULT_PAGE_SIZE: Int = 50

        /** A few pages per pass; a complete sweep may span several passes. */
        const val DEFAULT_MAX_PAGES: Int = 3
    }
}
