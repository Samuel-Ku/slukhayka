package com.slukhayka.audiobooks.data.metadata

import com.slukhayka.audiobooks.data.EditionId
import com.slukhayka.audiobooks.data.LanguageCode
import com.slukhayka.audiobooks.data.db.AudiobookDao
import com.slukhayka.audiobooks.data.db.BookRow
import com.slukhayka.audiobooks.data.duration.DurationBuckets
import com.slukhayka.audiobooks.data.source.GlobalSearchResult
import com.slukhayka.audiobooks.data.source.UNKNOWN_SOURCE_ID
import kotlinx.coroutines.CancellationException

/**
 * Resolves a search card's duration when its Sources point to one Edition.
 * The local Edition wins, and a shared hit can fill that Edition's local gap.
 */
class SearchDurationResolver(
    private val dao: AudiobookDao,
    private val sharedStore: SharedBookMetaStore?
) {
    private val durationCache = EditionDurationCache(dao, sharedStore)

    private data class Rendition(val key: String, val keylessSourceUrl: String?)
    private data class Target(val rendition: Rendition, val local: BookRow?) {
        val knownSeconds: Long?
            get() = local?.totalDurationSeconds?.takeIf(DurationBuckets::hasKnownDuration)
    }

    suspend fun resolve(results: List<GlobalSearchResult>): List<GlobalSearchResult> {
        if (sharedStore == null) return results

        val targets = results.map { result ->
            result.rendition()?.let { rendition ->
                Target(rendition, localEdition(rendition))
            }
        }
        val hits = durationCache.read(targets.mapNotNull { target ->
            target?.takeIf { it.knownSeconds == null }?.rendition?.key
        })

        return results.zip(targets).map { (result, target) ->
            if (target == null) return@map result
            target.knownSeconds?.let { return@map result.copy(durationSeconds = it) }
            val hit = hits[target.rendition.key] ?: return@map result
            val local = target.local
            val filled = local != null && durationCache.fill(local, hit)
            val latestLocal = if (local != null && !filled) {
                localEdition(target.rendition)?.totalDurationSeconds?.takeIf(DurationBuckets::hasKnownDuration)
            } else null
            result.copy(durationSeconds = latestLocal ?: hit)
        }
    }

    private suspend fun localEdition(rendition: Rendition): BookRow? =
        try {
            val url = rendition.keylessSourceUrl
            if (url == null) {
                dao.findBookByEditionId(rendition.key)
            } else {
                dao.findBooksBySourceUrl(url).singleOrNull { it.durationEditionKey() == rendition.key }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }

    private fun GlobalSearchResult.rendition(): Rendition? =
        sources.map { source ->
            val keylessUrl = source.url.takeIf { mergeKey.isBlank() }
            val editionNarrator = if (keylessUrl != null && narrator.isBlank() && source.sourceId != UNKNOWN_SOURCE_ID) {
                "${source.sourceId} narrator"
            } else narrator
            val key = source.editionId.takeIf { it.isNotBlank() && keylessUrl == null }
                ?: EditionId.forBook(
                    mergeKey,
                    source.url,
                    editionNarrator,
                    LanguageCode.normalize(source.language).orEmpty()
                )
            Rendition(key, keylessUrl)
        }.distinct().singleOrNull()
}
