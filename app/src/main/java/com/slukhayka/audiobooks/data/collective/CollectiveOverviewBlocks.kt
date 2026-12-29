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
                val currentKeys = persistedKeys(sourceIds)
                val candidates = (currentKeys + lastGood.keys).distinct()
                val canonicalKinds = candidates.mapNotNull { key ->
                    parseCollectiveBlockKey(key)?.takeIf { it.provenanceContext.isNotEmpty() }
                        ?.let { it.sourceId to it.kind }
                }.toSet()
                // A deleted context key is no longer discoverable. Recheck it explicitly.
                for (key in candidates) {
                    val ref = parseCollectiveBlockKey(key) ?: continue
                    if (ref.provenanceContext.isEmpty() && (ref.sourceId to ref.kind) in canonicalKinds) {
                        next.remove(key) // a canonical row retires the legacy block
                        continue
                    }
                    currentCoroutineContext().ensureActive()
                    try {
                        val block = store.active(key)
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

    suspend fun read(sourceIds: List<String> = collectiveBlockSources().map { it.id }): List<CollectiveFeedBlock> {
        val keys = persistedKeys(sourceIds)
        val canonicalKinds = keys.mapNotNull { key ->
            parseCollectiveBlockKey(key)?.takeIf { it.provenanceContext.isNotEmpty() }
                ?.let { it.sourceId to it.kind }
        }.toSet()
        return keys.mapNotNull { key ->
            val ref = parseCollectiveBlockKey(key) ?: return@mapNotNull null
            if (ref.provenanceContext.isEmpty() && (ref.sourceId to ref.kind) in canonicalKinds) {
                return@mapNotNull null
            }
            try {
                store.active(key)?.takeIf { block ->
                    block.blockKey == key && ref.sourceId == block.sourceId && ref.kind == block.kind &&
                        block.cards.isNotEmpty()
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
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
                if (discovered.any { it != legacy }) {
                    discovered.distinct().sorted()
                } else {
                    (listOf(legacy) + discovered).distinct().sorted()
                }
            }
        }

    private fun ordered(sourceIds: List<String>, blocks: List<CollectiveFeedBlock>): List<CollectiveFeedBlock> =
        blocks.sortedWith(compareBy<CollectiveFeedBlock> { sourceIds.indexOf(it.sourceId) }
            .thenBy { it.kind.ordinal }.thenBy { it.blockKey })
}
