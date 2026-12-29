package com.slukhayka.audiobooks.data.metadata

import com.slukhayka.audiobooks.data.EditionId
import com.slukhayka.audiobooks.data.LanguageCode
import com.slukhayka.audiobooks.data.db.AudiobookDao
import com.slukhayka.audiobooks.data.db.BookRow
import kotlinx.coroutines.CancellationException

internal fun BookRow.durationEditionKey(): String = EditionId.forBook(
    mergeKey.orEmpty(),
    sourceUrl.ifBlank { id },
    narrator,
    LanguageCode.normalize(language).orEmpty()
)

/** Reuses shareable totals for a single rendition and fills only local gaps. */
internal class EditionDurationCache(
    private val dao: AudiobookDao,
    private val sharedStore: SharedBookMetaStore?
) {
    suspend fun read(keys: Collection<String>): Map<String, Long> {
        val store = sharedStore ?: return emptyMap()
        if (keys.isEmpty()) return emptyMap()
        return try {
            store.getDurations(keys.distinct()).filterValues(DurationSanity::isShareable)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            emptyMap()
        }
    }

    suspend fun fill(book: BookRow, seconds: Long): Boolean {
        if (book.sourceUrl.isBlank()) return false
        return try {
            dao.fillMissingBookDuration(book, seconds)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            false
        }
    }
}
