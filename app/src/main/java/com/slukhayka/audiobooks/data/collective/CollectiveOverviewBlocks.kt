package com.slukhayka.audiobooks.data.collective

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.mapLatest

/** Reads persisted overview blocks; source refresh belongs to its explicit owner. */
class CollectiveOverviewBlocks(
    private val store: CollectiveFeedBlockStore
) {
    /** Observes local commits in source/kind order, retaining each key's last good payload. */
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    fun observe(sourceIds: List<String> = collectiveBlockSources().map { it.id }): Flow<List<CollectiveFeedBlock>> =
        flow {
            var lastGood = emptyMap<String, CollectiveFeedBlock>()
            store.observeSourceChanges(sourceIds.distinct()).mapLatest {
                val next = lastGood.toMutableMap()
                // A deleted context key is no longer discoverable. Recheck it explicitly.
                for (key in (persistedKeys(sourceIds) + lastGood.keys).distinct()) {
                    currentCoroutineContext().ensureActive()
                    try {
                        val block = store.active(key)
                        val ref = parseCollectiveBlockKey(key) ?: continue
                        when {
                            block == null -> if (key in next && !store.hasStoredRow(key)) next.remove(key)
                            block.blockKey != key -> next.remove(key) // legacy fallback
                            block.sourceId == ref.sourceId && block.kind == ref.kind && block.hasCompleteCards() ->
                                next[key] = block
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        // No authoritative removal on a failed read.
                    }
                }
                currentCoroutineContext().ensureActive()
                next
            }.collect { snapshot ->
                lastGood = snapshot
                emit(ordered(sourceIds, snapshot.values.toList()))
            }
        }.distinctUntilChanged()

    suspend fun read(sourceIds: List<String> = collectiveBlockSources().map { it.id }): List<CollectiveFeedBlock> =
        persistedKeys(sourceIds).mapNotNull { key ->
            try {
                store.active(key)?.takeIf { block ->
                    val ref = parseCollectiveBlockKey(key)
                    block.blockKey == key && ref != null && ref.sourceId == block.sourceId && ref.kind == block.kind &&
                        block.cards.isNotEmpty()
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
        }

    private suspend fun persistedKeys(sourceIds: List<String>): List<String> =
        sourceIds.distinct().flatMap { sourceId ->
            CollectiveBlockKind.entries.flatMap { kind ->
                val legacy = collectiveBlockKey(sourceId, kind)
                val discovered = try {
                    store.keys(sourceId, kind)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    emptyList()
                }
                (listOf(legacy) + discovered).distinct().sorted()
            }
        }

    private fun ordered(sourceIds: List<String>, blocks: List<CollectiveFeedBlock>): List<CollectiveFeedBlock> =
        blocks.sortedWith(compareBy<CollectiveFeedBlock> { sourceIds.indexOf(it.sourceId) }
            .thenBy { it.kind.ordinal }.thenBy { it.blockKey })
}
