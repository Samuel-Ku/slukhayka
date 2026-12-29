package com.slukhayka.audiobooks.data.collective

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * #527 — the shared block delta: a newer remote observation is mirrored into
 * the local snapshot (so «Огляд» shows it without repeating the source
 * request), an older one is not, the pass is bounded, and a failing transport
 * leaves the cursor and the local blocks untouched.
 */
class CollectiveBlockSyncTest {

    private val key = collectiveBlockKey("audiobookmp3", CollectiveBlockKind.NEW_ARRIVALS)

    private fun block(
        fetchedAt: Long,
        title: String = "Книга",
        version: Long = 1L,
        revision: Long = 0L
    ) = CollectiveFeedBlock(
        blockKey = key,
        sourceId = "audiobookmp3",
        kind = CollectiveBlockKind.NEW_ARRIVALS,
        name = "Новинки audiobook-mp3",
        provenanceUrl = "https://audiobook-mp3.com/uk",
        cards = listOf(
            CollectiveBlockCard("audiobookmp3", "https://audiobook-mp3.com/uk-audio-$title", title, "Автор")
        ),
        fetchedAt = fetchedAt,
        staleAfter = fetchedAt + CollectiveBlockPolicy.NEW_ARRIVALS_TTL_MS,
        version = version,
        lastAttempt = CollectiveAttempt(fetchedAt, CollectiveAttemptStatus.SUCCESS),
        revision = revision
    )

    private class FakeStore(private val pages: List<CollectiveBlockPage>, var failing: Boolean = false) :
        CollectiveBlockStore {
        var calls = 0
            private set

        override suspend fun getBlocksPage(after: CollectiveBlockCursor?, limit: Int): CollectiveBlockPage {
            if (failing) throw IllegalStateException("network down")
            val index = calls.coerceAtMost(pages.size - 1)
            calls++
            return pages.getOrElse(index) { CollectiveBlockPage(emptyList(), null) }
        }
    }

    @Test
    fun `middle block activation exception preserves cursor and retry completes the page`() = runBlocking {
        val before = CollectiveBlockCursor(1L, "before")
        val after = CollectiveBlockCursor(4L, "after")
        val page = CollectiveBlockPage(listOf(block(10L, "A"), block(20L, "B"), block(30L, "C")), after)
        val cursors = InMemoryCollectiveBlockSyncCursorStore(before)
        val reads = mutableListOf<CollectiveBlockCursor?>()
        val remote = object : CollectiveBlockStore {
            override suspend fun getBlocksPage(after: CollectiveBlockCursor?, limit: Int): CollectiveBlockPage {
                reads += after
                return page
            }
        }
        val backing = InMemoryCollectiveFeedBlockStore()
        val activated = linkedSetOf<String>()
        var fail = true
        val local = object : CollectiveFeedBlockStore by backing {
            override suspend fun activateIfNewer(block: CollectiveFeedBlock): Boolean {
                val title = block.cards.single().title
                if (title == "B" && fail) throw IllegalStateException("controlled Room failure")
                val accepted = backing.activateIfNewer(block)
                if (accepted) activated += title
                return accepted
            }
        }
        assertEquals(1, CollectiveBlockSync(remote, local, cursors, maxPages = 1).syncOnce(pageSize = 3))
        assertEquals(setOf("A"), activated)
        assertEquals("A", backing.active(key)!!.cards.single().title)
        assertEquals(before, cursors.load())
        fail = false
        assertEquals(2, CollectiveBlockSync(remote, local, cursors, maxPages = 1).syncOnce(pageSize = 3))
        assertEquals(listOf(before, before), reads)
        assertEquals(setOf("A", "B", "C"), activated)
        assertEquals("C", backing.active(key)!!.cards.single().title)
        assertEquals(after, cursors.load())
    }

    @Test
    fun `deliberately rejected middle block does not prevent consuming the page`() = runBlocking {
        val after = CollectiveBlockCursor(4L, "after")
        val cursors = InMemoryCollectiveBlockSyncCursorStore()
        val backing = InMemoryCollectiveFeedBlockStore()
        val visited = mutableListOf<String>()
        val local = object : CollectiveFeedBlockStore by backing {
            override suspend fun activateIfNewer(block: CollectiveFeedBlock): Boolean {
                val title = block.cards.single().title
                visited += title
                return if (title == "B") false else backing.activateIfNewer(block)
            }
        }
        val remote = FakeStore(listOf(CollectiveBlockPage(
            listOf(block(10L, "A"), block(20L, "B"), block(30L, "C")), after)))
        assertEquals(2, CollectiveBlockSync(remote, local, cursors, maxPages = 1).syncOnce(pageSize = 3))
        assertEquals(listOf("A", "B", "C"), visited)
        assertEquals("C", backing.active(key)!!.cards.single().title)
        assertEquals(after, cursors.load())
    }

    @Test
    fun `block transport and middle activation cancellation propagate without cursor advancement`() = runBlocking {
        for (phase in listOf("fetch", "activate")) {
            val before = CollectiveBlockCursor(1L, "before")
            val cursors = InMemoryCollectiveBlockSyncCursorStore(before)
            val backing = InMemoryCollectiveFeedBlockStore()
            val local = object : CollectiveFeedBlockStore by backing {
                override suspend fun activateIfNewer(block: CollectiveFeedBlock): Boolean {
                    if (block.cards.single().title == "B") throw kotlinx.coroutines.CancellationException("controlled activation cancellation")
                    return backing.activateIfNewer(block)
                }
            }
            val remote = object : CollectiveBlockStore {
                override suspend fun getBlocksPage(after: CollectiveBlockCursor?, limit: Int): CollectiveBlockPage {
                    if (phase == "fetch") throw kotlinx.coroutines.CancellationException("controlled fetch cancellation")
                    return CollectiveBlockPage(listOf(block(10L, "A"), block(20L, "B"), block(30L, "C")), CollectiveBlockCursor(4L, "after"))
                }
            }
            var propagated = false
            try {
                CollectiveBlockSync(remote, local, cursors).syncOnce(pageSize = 3)
            } catch (_: kotlinx.coroutines.CancellationException) { propagated = true }
            org.junit.Assert.assertTrue(phase, propagated)
            assertEquals(before, cursors.load())
            assertEquals(if (phase == "fetch") null else "A", backing.active(key)?.cards?.single()?.title)
        }
    }

    @Test
    fun `a newer remote observation is mirrored locally`() = runBlocking {
        val local = InMemoryCollectiveFeedBlockStore()
        val cursor = CollectiveBlockCursor(10L, "doc-1")
        val store = FakeStore(listOf(CollectiveBlockPage(listOf(block(10L, "Нова")), cursor)))
        val cursorStore = InMemoryCollectiveBlockSyncCursorStore()

        val applied = CollectiveBlockSync(store, local, cursorStore).syncOnce(pageSize = 50)

        assertEquals(1, applied)
        assertEquals(listOf("Нова"), local.active(key)!!.cards.map { it.title })
        assertEquals(cursor, cursorStore.load())
    }

    @Test
    fun `an older remote observation never replaces a newer local one`() = runBlocking {
        val local = InMemoryCollectiveFeedBlockStore()
        local.activate(block(100L, "Локальна"))
        val store = FakeStore(
            listOf(CollectiveBlockPage(listOf(block(10L, "Стара")), CollectiveBlockCursor(10L, "d")))
        )
        val cursorStore = InMemoryCollectiveBlockSyncCursorStore()

        val applied = CollectiveBlockSync(store, local, cursorStore).syncOnce(pageSize = 50)

        assertEquals(0, applied)
        assertEquals(listOf("Локальна"), local.active(key)!!.cards.map { it.title })
        // The cursor still advances: the page WAS consumed.
        assertEquals(CollectiveBlockCursor(10L, "d"), cursorStore.load())
    }

    @Test
    fun `the pass is bounded and a short page ends it`() = runBlocking {
        val local = InMemoryCollectiveFeedBlockStore()
        val store = FakeStore(
            listOf(
                CollectiveBlockPage(List(5) { block(it.toLong() + 1L + 100L, "A$it") }, CollectiveBlockCursor(200L, "d2"), endReached = true),
                CollectiveBlockPage(List(5) { block(it.toLong() + 300L, "B$it") }, CollectiveBlockCursor(400L, "d4"))
            )
        )
        val cursorStore = InMemoryCollectiveBlockSyncCursorStore()

        val applied = CollectiveBlockSync(store, local, cursorStore).syncOnce(pageSize = 10)

        assertEquals(5, applied)
        assertEquals(1, store.calls)
        assertNull(cursorStore.load())
    }

    @Test
    fun `a failing transport leaves the cursor and the local block untouched`() = runBlocking {
        val local = InMemoryCollectiveFeedBlockStore()
        local.activate(block(100L, "Локальна"))
        val store = FakeStore(emptyList(), failing = true)
        val cursorStore = InMemoryCollectiveBlockSyncCursorStore(CollectiveBlockCursor(5L, "d5"))

        val applied = CollectiveBlockSync(store, local, cursorStore).syncOnce()

        assertEquals(0, applied)
        assertEquals(listOf("Локальна"), local.active(key)!!.cards.map { it.title })
        assertEquals(CollectiveBlockCursor(5L, "d5"), cursorStore.load())
    }

    @Test
    fun `cancelled local admission keeps the newer page available for the next sync`() = runBlocking {
        val committed = InMemoryCollectiveFeedBlockStore()
        committed.activate(block(100L, "Локальна"))
        val cancellation = CancellationException("Local admission cancelled before commit")
        var cancelAdmission = true
        val local = object : CollectiveFeedBlockStore by committed {
            override suspend fun activateIfNewer(block: CollectiveFeedBlock): Boolean {
                if (cancelAdmission) throw cancellation
                return committed.activateIfNewer(block)
            }
        }
        val remoteCursor = CollectiveBlockCursor(200L, "newer-page")
        val store = object : CollectiveBlockStore {
            override suspend fun getBlocksPage(after: CollectiveBlockCursor?, limit: Int): CollectiveBlockPage =
                if (after == remoteCursor) CollectiveBlockPage(emptyList(), null)
                else CollectiveBlockPage(listOf(block(200L, "Нова")), remoteCursor)
        }
        val sync = CollectiveBlockSync(store, local, InMemoryCollectiveBlockSyncCursorStore())

        val propagated = try {
            sync.syncOnce()
            null
        } catch (error: CancellationException) {
            error
        }
        assertTrue(
            "Cancelled admission must stop sync before acknowledging the page",
            propagated === cancellation || propagated?.cause === cancellation
        )
        assertEquals("Local admission cancelled before commit", propagated?.message)
        assertEquals(listOf("Локальна"), local.active(key)!!.cards.map { it.title })

        cancelAdmission = false
        assertEquals(1, sync.syncOnce())
        assertEquals(listOf("Нова"), local.active(key)!!.cards.map { it.title })
    }

    @Test
    fun `the server revision orders the delta, not the device clock`() = runBlocking {
        val local = InMemoryCollectiveFeedBlockStore()
        local.activate(block(1_000L, "Локальна", version = 1L, revision = 5L))
        // A newer SERVER row observed earlier on its own device still wins: the
        // fetchedAt is the observation time, never the order of the lane.
        val remote = block(10L, "Спільна", version = 1L, revision = 6L)
        val store = FakeStore(
            listOf(CollectiveBlockPage(listOf(remote), CollectiveBlockCursor(6L, "doc-6")))
        )

        val applied = CollectiveBlockSync(store, local, InMemoryCollectiveBlockSyncCursorStore())
            .syncOnce(pageSize = 50)

        assertEquals(1, applied)
        assertEquals(listOf("Спільна"), local.active(key)!!.cards.map { it.title })
        assertEquals(6L, local.active(key)!!.revision)
    }

    @Test
    fun `a lower server revision never overwrites a newer activation`() = runBlocking {
        val local = InMemoryCollectiveFeedBlockStore()
        local.activate(block(1_000L, "Новіша", version = 3L, revision = 9L))
        val store = FakeStore(
            listOf(
                CollectiveBlockPage(
                    listOf(block(9_999L, "Стара", version = 1L, revision = 8L)),
                    CollectiveBlockCursor(8L, "doc-8")
                )
            )
        )

        val applied = CollectiveBlockSync(store, local, InMemoryCollectiveBlockSyncCursorStore())
            .syncOnce(pageSize = 50)

        assertEquals(0, applied)
        assertEquals(listOf("Новіша"), local.active(key)!!.cards.map { it.title })
        assertEquals(9L, local.active(key)!!.revision)
    }

    @Test
    fun `a legacy row without a revision still mirrors by observation time`() = runBlocking {
        val local = InMemoryCollectiveFeedBlockStore()
        local.activate(block(10L, "Стара", revision = 0L))
        val store = FakeStore(
            listOf(
                CollectiveBlockPage(
                    listOf(block(20L, "Легасі-новіша", revision = 0L)),
                    CollectiveBlockCursor(0L, "legacy-doc")
                )
            )
        )

        val applied = CollectiveBlockSync(store, local, InMemoryCollectiveBlockSyncCursorStore())
            .syncOnce(pageSize = 50)

        assertEquals(1, applied)
        assertEquals(listOf("Легасі-новіша"), local.active(key)!!.cards.map { it.title })
    }

    @Test
    fun `the cursor records the server revision, not fetchedAt`() = runBlocking {
        val local = InMemoryCollectiveFeedBlockStore()
        val cursorStore = InMemoryCollectiveBlockSyncCursorStore()
        val remote = block(123L, "Книга", revision = 42L)
        val store = FakeStore(
            listOf(CollectiveBlockPage(listOf(remote), CollectiveBlockCursor(42L, "doc-42")))
        )

        CollectiveBlockSync(store, local, cursorStore).syncOnce(pageSize = 50)

        assertEquals(CollectiveBlockCursor(42L, "doc-42"), cursorStore.load())
    }

    private class DocumentOrderedStore : CollectiveBlockStore {
        val rows = sortedMapOf<String, CollectiveFeedBlock>()
        var calls = 0
        override suspend fun getBlocksPage(after: CollectiveBlockCursor?, limit: Int): CollectiveBlockPage {
            calls++
            val remaining = rows.entries.filter { after == null || it.key > after.documentId }
            val page = remaining.take(limit)
            return CollectiveBlockPage(
                page.map { it.value },
                page.lastOrNull()?.let { CollectiveBlockCursor(it.value.revision, it.key) },
                endReached = remaining.size <= limit
            )
        }
    }

    @Test
    fun `independent insertion and update behind a persisted cursor arrive next sweep`() = runBlocking {
        val local = InMemoryCollectiveFeedBlockStore()
        val cursors = InMemoryCollectiveBlockSyncCursorStore()
        val store = DocumentOrderedStore()
        val otherKey = collectiveBlockKey("other", CollectiveBlockKind.NEW_ARRIVALS)
        store.rows["z"] = block(100L, "A", revision = 10L)
        store.rows["zz"] = block(100L, "tail", revision = 1L).copy(blockKey = "tail")
        CollectiveBlockSync(store, local, cursors, maxPages = 1).syncOnce(pageSize = 1)
        assertEquals(CollectiveBlockCursor(10L, "z"), cursors.load())

        store.rows["a"] = block(1L, "B", revision = 1L).copy(blockKey = otherKey)
        // A new sync object represents a restart with the same durable position.
        CollectiveBlockSync(store, local, cursors, maxPages = 1).syncOnce(pageSize = 1)
        assertNull(cursors.load())
        CollectiveBlockSync(store, local, cursors, maxPages = 1).syncOnce(pageSize = 1)
        assertEquals("B", local.active(otherKey)!!.cards.single().title)

        store.rows["a"] = store.rows.getValue("a").copy(
            revision = 2L, cards = block(1L, "B updated").cards
        )
        repeat(3) {
            CollectiveBlockSync(store, local, cursors, maxPages = 1).syncOnce(pageSize = 1)
        }
        assertEquals("B updated", local.active(otherKey)!!.cards.single().title)
        assertEquals(6, store.calls)
    }

    @Test
    fun `a migrated revision cursor cannot permanently exclude lower revision or legacy rows`() = runBlocking {
        val store = DocumentOrderedStore()
        store.rows["a"] = block(20L, "legacy", revision = 0L)
        val cursors = InMemoryCollectiveBlockSyncCursorStore(CollectiveBlockCursor(99L, "z"))
        val local = InMemoryCollectiveFeedBlockStore()
        CollectiveBlockSync(store, local, cursors, maxPages = 1).syncOnce(pageSize = 1)
        assertNull(cursors.load())
        CollectiveBlockSync(store, local, cursors, maxPages = 1).syncOnce(pageSize = 1)
        assertEquals("legacy", local.active(key)!!.cards.single().title)
    }

    @Test
    fun `an empty failure page does not rewind the sweep`() = runBlocking {
        val cursor = CollectiveBlockCursor(10L, "z")
        val cursors = InMemoryCollectiveBlockSyncCursorStore(cursor)
        val store = FakeStore(listOf(CollectiveBlockPage(emptyList(), null)))
        CollectiveBlockSync(store, InMemoryCollectiveFeedBlockStore(), cursors).syncOnce()
        assertEquals(cursor, cursors.load())
    }

    @Test
    fun `a null store is a no-op`() = runBlocking {
        val local = InMemoryCollectiveFeedBlockStore()
        val applied = CollectiveBlockSync(null, local, InMemoryCollectiveBlockSyncCursorStore()).syncOnce()

        assertEquals(0, applied)
        assertNull(local.active(key))
    }
}
