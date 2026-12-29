package com.slukhayka.audiobooks.data.collective

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

class CollectiveOverviewBlocksTest {
    private fun block(sourceId: String, kind: CollectiveBlockKind) = CollectiveFeedBlock(
        blockKey = collectiveBlockKey(sourceId, kind), sourceId = sourceId, kind = kind,
        name = "Блок", provenanceUrl = "https://sluhay.com.ua/detail",
        cards = listOf(CollectiveBlockCard(sourceId, "https://sluhay.com.ua/same-work", "Місто", "Автор")),
        fetchedAt = 1L, staleAfter = 2L, version = 1L,
        lastAttempt = CollectiveAttempt(1L, CollectiveAttemptStatus.SUCCESS)
    )

    @Test
    fun `a failed read retains the last complete block but a confirmed removal clears it`() = runBlocking {
        val a = block("sluhayua", CollectiveBlockKind.RECOMMENDATIONS)
        val b = block("sluhayua", CollectiveBlockKind.COLLECTIONS)
        var step = 0
        val local = object : CollectiveFeedBlockStore by InMemoryCollectiveFeedBlockStore() {
            override fun observeSourceChanges(sourceIds: List<String>) = kotlinx.coroutines.flow.flow {
                for (i in 0..2) {
                    step = i
                    emit(Unit)
                    acknowledgements.receive()
                }
            }
            val acknowledgements = Channel<Unit>(Channel.UNLIMITED)
            override suspend fun active(blockKey: String): CollectiveFeedBlock? = when (blockKey) {
                a.blockKey -> when (step) {
                    0 -> a
                    1 -> throw java.io.IOException("read failed")
                    else -> null
                }
                b.blockKey -> b.copy(version = step + 1L)
                else -> null
            }
        }
        val snapshots = mutableListOf<List<CollectiveFeedBlock>>()
        withTimeout(5_000) {
            CollectiveOverviewBlocks(local).observe(listOf("sluhayua")).collect {
                snapshots += it
                local.acknowledgements.send(Unit)
            }
        }
        assertEquals(listOf(listOf(a, b), listOf(a, b.copy(version = 2L)), listOf(b.copy(version = 3L))), snapshots)
    }

    @Test
    fun `a revocation supersedes a read still in flight`() = runBlocking {
        val a = block("sluhayua", CollectiveBlockKind.RECOMMENDATIONS)
        val events = Channel<Unit>(Channel.UNLIMITED)
        val entered = CompletableDeferred<Unit>()
        val first = CompletableDeferred<Unit>()
        var reads = 0
        val local = object : CollectiveFeedBlockStore by InMemoryCollectiveFeedBlockStore() {
            override fun observeSourceChanges(sourceIds: List<String>) = events.receiveAsFlow()
            override suspend fun active(blockKey: String): CollectiveFeedBlock? {
                if (blockKey != a.blockKey) return null
                return when (++reads) {
                    1 -> a
                    2 -> {
                        entered.complete(Unit)
                        try {
                            awaitCancellation()
                        } catch (_: CancellationException) {
                            a.copy(version = 2L) // the obsolete read completes despite cancellation
                        }
                    }
                    else -> null
                }
            }
        }
        val snapshots = mutableListOf<List<CollectiveFeedBlock>>()
        withTimeout(5_000) {
            val observer = launch {
                CollectiveOverviewBlocks(local).observe(listOf("sluhayua")).take(2).collect {
                    snapshots += it
                    first.complete(Unit)
                }
            }
            events.send(Unit)
            first.await()
            events.send(Unit)
            entered.await()
            events.send(Unit)
            observer.join()
        }
        assertEquals(listOf(listOf(a), emptyList<CollectiveFeedBlock>()), snapshots)
    }

    @Test
    fun `overview preserves all stored stale blocks and cross-block Work repeats`() = runBlocking {
        val local = InMemoryCollectiveFeedBlockStore()
        val arrivals = block("sluhayua", CollectiveBlockKind.NEW_ARRIVALS)
        val recs = block("sluhayua", CollectiveBlockKind.RECOMMENDATIONS)
        val collection = block("sluhayua", CollectiveBlockKind.COLLECTIONS)
        local.activate(arrivals)
        local.activate(recs)
        local.activate(collection)
        val shown = CollectiveOverviewBlocks(local).read(listOf("sluhayua"))
        assertEquals(listOf(arrivals, recs, collection), shown)
        assertEquals("same Work may repeat in meaningful blocks", listOf("Місто", "Місто", "Місто"),
            shown.flatMap { it.cards }.map { it.title })
    }

    @Test
    fun `overview hides a legacy block once a canonical block exists for its source and kind`() = runBlocking {
        val local = InMemoryCollectiveFeedBlockStore()
        val legacy = block("soundbooks", CollectiveBlockKind.COLLECTIONS)
        val canonicalKey = collectiveBlockKey(
            "soundbooks",
            CollectiveBlockKind.COLLECTIONS,
            "https://sound-books.net/collections/do-a"
        )
        val canonical = block("soundbooks", CollectiveBlockKind.COLLECTIONS).copy(
            blockKey = canonicalKey,
            provenanceUrl = "https://sound-books.net/collections/do-a",
            cards = listOf(CollectiveBlockCard(
                "soundbooks",
                "https://sound-books.net/new-a",
                "Нова A",
                "Автор"
            ))
        )
        local.activate(legacy)
        local.activate(canonical)

        assertEquals(listOf(canonical), CollectiveOverviewBlocks(local).read(listOf("soundbooks")))
        val observed = mutableListOf<List<CollectiveFeedBlock>>()
        CollectiveOverviewBlocks(local).observe(listOf("soundbooks")).take(1).collect {
            observed += it
        }
        assertEquals(listOf(listOf(canonical)), observed)
    }

    @Test
    fun `one failed persisted read preserves other stored blocks in source order`() = runBlocking {
        val local = InMemoryCollectiveFeedBlockStore()
        val collection = block("soundbooks", CollectiveBlockKind.COLLECTIONS)
        val arrivals = block("sluhayua", CollectiveBlockKind.NEW_ARRIVALS)
        val recs = block("sluhayua", CollectiveBlockKind.RECOMMENDATIONS)
        local.activate(collection)
        local.activate(arrivals)
        local.activate(recs)
        val unreliable = object : CollectiveFeedBlockStore by local {
            override suspend fun active(blockKey: String): CollectiveFeedBlock? {
                if (blockKey == "soundbooks|RECOMMENDATIONS") throw java.io.IOException("bad snapshot")
                return local.active(blockKey)
            }
        }
        assertEquals(listOf(collection, arrivals, recs),
            CollectiveOverviewBlocks(unreliable).read(listOf("soundbooks", "sluhayua")))
    }

    @Test
    fun `cancelled persisted read propagates and stops later block keys and sources`() {
        for (cancelKey in listOf("sluhayua|NEW_ARRIVALS", "sluhayua|RECOMMENDATIONS")) {
            val requested = mutableListOf<String>()
            val cancellation = kotlinx.coroutines.CancellationException("listener left")
            val local = object : CollectiveFeedBlockStore by InMemoryCollectiveFeedBlockStore() {
                override suspend fun active(blockKey: String): CollectiveFeedBlock? {
                    requested += blockKey
                    if (blockKey == cancelKey) throw cancellation
                    return null
                }
            }
            val thrown = assertThrows(kotlinx.coroutines.CancellationException::class.java) {
                runBlocking { CollectiveOverviewBlocks(local).read(listOf("sluhayua", "soundbooks")) }
            }
            assertSame(cancellation, thrown)
            val expectedReads = if (cancelKey == "sluhayua|NEW_ARRIVALS") {
                listOf("sluhayua|NEW_ARRIVALS")
            } else {
                listOf("sluhayua|NEW_ARRIVALS", "sluhayua|RECOMMENDATIONS")
            }
            assertEquals("cancellation prevents every later persisted read", expectedReads, requested)
        }
    }
}
