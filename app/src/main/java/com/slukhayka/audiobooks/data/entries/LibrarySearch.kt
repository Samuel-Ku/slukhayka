package com.slukhayka.audiobooks.data.entries

import com.slukhayka.audiobooks.data.db.AudiobookEntity
import com.slukhayka.audiobooks.data.merge.MergeKey
import com.slukhayka.audiobooks.data.search.SearchIndexNormalize
import com.slukhayka.audiobooks.data.search.SearchMatch
import com.slukhayka.audiobooks.data.source.SourceRegistry

/**
 * #737 / ADR-0041 — the offline, library-first half of search: the
 * listener's own Медіатека rows matched by title, author, real narrator,
 * series, genre or description, instantly and
 * with zero requests. The live Source Catalog results render BELOW these,
 * never above, so a book the listener owns is always the first hit — and an
 * owned book is still findable with the network down.
 *
 * Single-character queries match title and author only; metadata requires
 * at least two characters to avoid matching almost every description.
 * Catalog normalization, transliteration and one-edit matching extend literal hits.
 * Description corrections cover its first 512 characters to bound per-keystroke
 * work; literal substring matching always covers the entire description.
 *
 * A blank query is not a search: it returns the whole library (the screen
 * keeps its previous behaviour of showing every row when the field is
 * empty).
 */
fun List<AudiobookEntity>.matchingLibraryQuery(query: String): List<AudiobookEntity> =
    matchingLibraryRows(query) { it }

/** Keep the caller's ordering within each relevance group, including duplicate editions. */
internal fun <T> List<T>.matchingLibraryRows(query: String, entity: (T) -> AudiobookEntity): List<T> {
    val clean = query.trim()
    if (clean.isEmpty()) return this
    val tokens = if (clean.length > 1) SearchMatch.tokens(clean) else emptyList()
    val alternate = SearchMatch.alternate(clean)?.let(SearchMatch::tokens)
    val primary = mutableListOf<T>()
    val authors = mutableListOf<T>()
    val metadata = mutableListOf<T>()
    val corrected = mutableListOf<Pair<Int, T>>()
    for (row in this) {
        val book = entity(row)
        if (book.title.contains(clean, ignoreCase = true)) {
            primary += row
            continue
        }
        if (book.author.contains(clean, ignoreCase = true)) {
            authors += row
            continue
        }
        if (clean.length == 1) continue
        val narrator = book.narrator.takeUnless { it.isSourceNarratorPlaceholder() }.orEmpty()
        if (book.seriesTitle?.contains(clean, ignoreCase = true) == true ||
            book.genre.contains(clean, ignoreCase = true) ||
            book.description.contains(clean, ignoreCase = true) ||
            narrator.contains(clean, ignoreCase = true)
        ) {
            metadata += row
            continue
        }
        if (tokens.isEmpty()) continue
        val title = SearchIndexNormalize.searchableTitleField(book.title)
        val author = SearchIndexNormalize.personField(book.author)
        val extra = MergeKey.normalizePerson(
            listOfNotNull(book.seriesTitle, book.seriesIndex?.toString(), book.genre, book.description.take(512)).joinToString(" ")
        )
        val match = SearchMatch.matchIndexed(tokens, title, author, extra, narrator)
            ?: alternate?.let { SearchMatch.alternativeMatch(it, listOf(title, author, extra, SearchIndexNormalize.personField(narrator))) }
            ?: continue
        if (match.correction != null) corrected += match.rank to row
        else if (match.rank <= 3) primary += row
        else metadata += row
    }
    primary.addAll(authors)
    primary.addAll(metadata)
    corrected.sortedBy { it.first }.mapTo(primary) { it.second }
    return primary
}

private fun String.isSourceNarratorPlaceholder(): Boolean {
    val suffix = " narrator"
    return equals("4read Voice Narrator", ignoreCase = true) ||
        (endsWith(suffix, ignoreCase = true) &&
            dropLast(suffix.length) in SourceRegistry.ids())
}
