package com.slukhayka.audiobooks.ui.screens.collections

import com.slukhayka.audiobooks.data.LanguageCode
import com.slukhayka.audiobooks.data.db.AudiobookEntity
import com.slukhayka.audiobooks.data.facets.GenreIdentity
import com.slukhayka.audiobooks.data.merge.MergeKey
import com.slukhayka.audiobooks.data.metadata.DurationSanity
import com.slukhayka.audiobooks.data.source.GlobalSearchResult
import com.slukhayka.audiobooks.ui.displayAuthor
import com.slukhayka.audiobooks.ui.displayNarrator
import com.slukhayka.audiobooks.ui.screens.DiscoveryCollectionBook
import com.slukhayka.audiobooks.ui.screens.DiscoveryCollectionEdition

/** Preserve the stored membership id without displaying it as bibliographic text. */
internal fun collectionDisplayBook(
    bookId: String,
    availableBooks: Map<String, AudiobookEntity>,
    catalogueBooks: Map<String, DiscoveryCollectionBook>,
    completedKeys: Set<String>?,
    title: String = "",
    author: String = "",
    coverUrl: String? = null,
): DiscoveryCollectionBook {
    val catalogue = catalogueBooks[bookId]
    val local = availableBooks[bookId] ?: catalogue?.libraryBook
    val card = catalogue ?: if (local != null) {
        val duration = local.totalDurationSeconds.takeIf(DurationSanity::isPlausible)
        val language = LanguageCode.normalize(local.language)
        DiscoveryCollectionBook(
            result = GlobalSearchResult(
                title = local.title, author = local.displayAuthor, narrator = local.displayNarrator,
                mergeKey = local.mergeKey.orEmpty(), catalogWorkId = local.workId?.takeIf(String::isNotBlank),
                coverImageUrl = local.coverImageUrl ?: coverUrl,
                durationSeconds = duration, language = language.orEmpty(), sources = emptyList(),
            ),
            genres = GenreIdentity.fromSourceText(local.genre).map { it.label }.toSet(),
            // The local row proves correlated rendition facts, not an Edition
            // identity. Opening it uses the actual Entry id supplied by the host.
            editions = listOf(DiscoveryCollectionEdition("", language, duration, local.displayNarrator)),
        )
    } else {
        DiscoveryCollectionBook(result = GlobalSearchResult(
            title = title, author = author, mergeKey = MergeKey.keyFor(title, author),
            coverImageUrl = coverUrl, sources = emptyList(),
        ))
    }
    val canonicalWorkId = card.result.catalogWorkId?.takeIf(String::isNotBlank)
        ?: local?.workId?.takeIf(String::isNotBlank)
    val completed = completedKeys?.let { keys ->
        if (canonicalWorkId != null) canonicalWorkId in keys else bookId in keys || card.result.key.takeIf(String::isNotBlank)?.let { it in keys } == true ||
            card.result.mergeKey.takeIf(String::isNotBlank)?.let { it in keys } == true ||
            card.result.sources.any { it.url in keys }
    } ?: card.completed
    return card.copy(memberKey = bookId, libraryBook = local, completed = completed)
}
