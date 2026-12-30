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
fun List<AudiobookEntity>.matchingLibraryQuery(query: String, cache: LibrarySearchCache? = null): List<AudiobookEntity> =
    matchingLibraryRows(query, cache) { it }

/** Keep the caller's ordering within each relevance group, including duplicate editions. */
internal fun <T> List<T>.matchingLibraryRows(query: String, cache: LibrarySearchCache?, entity: (T) -> AudiobookEntity): List<T> {
    val clean = query.trim()
    if (clean.isEmpty()) return this
    val literal = if (cache != null && clean.length > 1) clean.literalFold() else null
    val tokens = if (clean.length > 1) SearchMatch.tokens(clean) else emptyList()
    val alternate = SearchMatch.alternate(clean)?.let(SearchMatch::tokens)
    val latinPrefixes = if (tokens.size == 1 && SearchMatch.latinTransliterationToken(tokens.single())) {
        HashMap<String, Boolean>()
    } else null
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
        val cached = cache?.cachedFields(book)
        val prepare = cached == null && cache != null && book.description.length <= 1024
        if (book.seriesTitle?.contains(clean, ignoreCase = true) == true ||
            book.genre.contains(clean, ignoreCase = true) ||
            narrator.contains(clean, ignoreCase = true) ||
            (prepare && clean in book.description)
        ) {
            metadata += row
            continue
        }
        // After a case-sensitive miss, fold once for this comparison and later keystrokes.
        val description = if (prepare) book.description.literalFold() else cached?.description
        val inDescription = if (description != null && literal != null) literal in description
            else book.description.contains(clean, ignoreCase = true)
        if (inDescription) {
            metadata += row
            continue
        }
        if (tokens.isEmpty()) continue
        val fields = cache?.fields(book, narrator, description) ?: LibraryFields(book, narrator)
        val words = fields.words ?: fields.values.flatMap { it.split(' ') }
        val match = SearchMatch.matchNormalized(tokens, fields.values, words, latinPrefixes)
            ?: alternate?.let { SearchMatch.alternativeMatch(it, fields.values, words) }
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

// String.regionMatches(ignoreCase = true) compares upper-then-lower case.
// Leave supplementary characters to the platform's original comparison.
private fun String.literalFold(): String? {
    val chars = toCharArray()
    for (i in chars.indices) {
        if (chars[i].isSurrogate()) return null
        chars[i] = chars[i].uppercaseChar().lowercaseChar()
    }
    return chars.concatToString()
}

internal class LibraryFields(book: AudiobookEntity, narrator: String, val description: String? = null) {
    val series = book.seriesTitle
    val index = book.seriesIndex
    val values = listOf(
        SearchIndexNormalize.searchableTitleField(book.title),
        SearchIndexNormalize.personField(book.author),
        MergeKey.normalizePerson(
            listOfNotNull(series, index?.toString(), book.genre, book.description.take(512)).joinToString(" ")
        ),
        SearchIndexNormalize.personField(narrator)
    )
    var words: List<String>? = null
    val chars = values.sumOf { it.length } + (description?.length ?: 0)
}

/** One screen snapshot. Only literal misses pay for normalization. Keep the first
 * rows that fit instead of evicting every entry on each oversized scan. */
class LibrarySearchCache {
    private val entries = java.util.IdentityHashMap<AudiobookEntity, LibraryFields>()
    private var remainingChars = 5_000_000
    private val vocabulary = HashMap<String, String>()
    private var remainingWords = 400_000

    // A word object per occurrence would keep tens of MB alive for long descriptions.
    // Once the dictionary fills up, keep just the normalized strings for later rows.
    private fun sharedWords(values: List<String>): List<String>? {
        if (vocabulary.size >= 16_384 || remainingWords <= 0) return null
        val words = ArrayList<String>()
        for (field in values) for (word in field.split(' ')) {
            if (word.length > 64 || vocabulary.size >= 16_384 || words.size >= remainingWords) return null
            words += vocabulary.getOrPut(word) { word }
        }
        remainingWords -= words.size
        return words
    }

    internal fun cachedFields(book: AudiobookEntity): LibraryFields? = entries[book]

    internal fun fields(book: AudiobookEntity, narrator: String, description: String?): LibraryFields {
        // Series projections are mutable and excluded from entity equality.
        val old = entries[book]
        if (old != null && old.series == book.seriesTitle && old.index == book.seriesIndex) return old
        if (old != null) {
            entries.remove(book)
            remainingChars += old.chars
            remainingWords += old.words?.size ?: 0
        }
        val fields = LibraryFields(book, narrator, description)
        if (entries.size < 6000 && fields.chars <= remainingChars) {
            entries[book] = fields
            remainingChars -= fields.chars
            fields.words = sharedWords(fields.values)
        }
        return fields
    }
}
