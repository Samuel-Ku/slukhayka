package com.slukhayka.audiobooks.data.collective

import com.slukhayka.audiobooks.data.collections.MiniJson

/**
 * #532 — the bundled COLD-START seed of verified Ukrainian books. It is the
 * same public shape as a collective card ([CollectiveCardLimits] is the gate),
 * so a seed entry can never carry a search query, a cookie, a contributor
 * identity or a track URL — only the book's public facts and the source that
 * serves it. An entry the limits reject is dropped, never half-imported.
 *
 * The seed is DATA (an asset), so growing it is a content change: a clean
 * install gets a local «Огляд» with no Firestore and no Source request.
 */
object CatalogSeedCodec {

    const val MAX_ENTRIES: Int = 60

    /** Parses the bundled JSON array; malformed or foreign documents are empty. */
    fun parse(json: String): List<CollectiveCardPublication> {
        val root = MiniJson.parse(json) as? List<*> ?: return emptyList()
        return root
            .take(MAX_ENTRIES)
            .mapNotNull { item ->
                @Suppress("UNCHECKED_CAST")
                val map = item as? Map<String, Any> ?: return@mapNotNull null
                CollectiveCardCodec.fromMap(map)
            }
            .filter { CollectiveCardLimits.isPublishable(it) }
    }
}

/**
 * #532 — imports the bundled seed through the ORDINARY merge-on-write path
 * ([SourceCatalog.applyCollectiveCard]): the existing Work/Edition/Source
 * upsert runs, tombstones keep blocking, and a refused or duplicate entry is a
 * no-op. Exceptional failures leave the seed eligible for a later retry.
 * It makes ZERO network requests — a clean install shows local content without
 * Firestore or any Source.
 */
class CatalogSeedImporter(
    private val apply: suspend (CollectiveCardPublication) -> Boolean
) {

    data class Result(val imported: Int, val failed: Int)

    /** @return how many seed entries actually landed this run. */
    suspend fun importOnce(seed: List<CollectiveCardPublication>): Int = importResult(seed).imported

    /** Refusals are final; exceptions leave entries eligible for retry. */
    suspend fun importResult(seed: List<CollectiveCardPublication>): Result {
        var imported = 0
        var failed = 0
        for (entry in seed) {
            val accepted = try {
                apply(entry)
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                // Cancellation is never a per-entry failure to swallow.
                throw cancelled
            } catch (e: Exception) {
                failed++
                false
            }
            if (accepted) imported++
        }
        return Result(imported, failed)
    }
}
