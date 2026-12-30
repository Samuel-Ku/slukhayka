package com.slukhayka.audiobooks.data.collections

import com.slukhayka.audiobooks.data.merge.MergeKey
import com.slukhayka.audiobooks.data.metadata.NormalizationMemo
import com.slukhayka.audiobooks.data.source.GlobalSearchResult
import java.text.Normalizer

/**
 * Spec-16 T1 — the smart-collections matcher (pure JVM, no Android, no
 * network, no database).
 *
 * Takes the curated [CollectionList]s and the catalog union
 * ([GlobalSearchResult] cards — one card per Work) and returns, for each
 * collection, only the cards that are actually present. A match requires at
 * least author agreement:
 *
 *  - entry with a title → the book matches when BOTH the normalized author
 *    and the normalized title agree;
 *  - entry without a title (author-only fallback) → every catalog book of
 *    that author belongs to the collection;
 *  - a blank author never matches anything — a book never appears under an
 *    entry it does not match.
 *
 * An entry that matches nothing contributes nothing — the matcher never
 * fabricates a card (the enrichment-spike fallback: hide non-matches).
 * Several catalog cards sharing the entry's normalized title all match — the
 * union already collapses one Work into one card, so this is the same book in
 * practice.
 *
 * Normalization reuses the [MergeKey] rule the catalog union itself merges on
 * (case-fold, punctuation strip, whitespace collapse, subtitle cut at
 * ':' / '—' / '–') and adds two collection-specific folds on top:
 *
 *  - **Diacritics:** NFKD decomposition + combining-mark drop, so
 *    «García» ≈ «Garcia» (the mark is not a letter, so MergeKey alone would
 *    keep precomposed accents apart);
 *  - **Parenthetical annotation trimming:** a trailing «(повне видання)» /
 *    «(роман)» group is cut BEFORE the MergeKey rule (which would otherwise
 *    keep its words), so «Кобзар (повне видання)» ≈ «Кобзар».
 */
object CollectionMatcher {

    /** One collection with only its matched catalog cards. */
    data class MatchedCollection(
        val id: String,
        val name: String,
        val sourceNote: String,
        val books: List<GlobalSearchResult>
    )

    /**
     * #1589 — the achievements pass compares own-library books against every
     * curated entry on every Room invalidation, so the same title/author is
     * normalized thousands of times per pass. The rule is pure; the memo makes
     * a repeat a lookup. See [NormalizationMemo].
     */
    private val titleMemo = NormalizationMemo()
    private val authorMemo = NormalizationMemo()

    /** Normalizes a title: annotation trim + MergeKey title rule + diacritics. */
    fun normalizeTitle(title: String): String = titleMemo.normalized(title) { raw ->
        dropDiacritics(MergeKey.normalizeTitle(stripTrailingParenthetical(raw)))
    }

    /** Normalizes an author: annotation trim + MergeKey person rule + diacritics. */
    fun normalizeAuthor(author: String): String = authorMemo.normalized(author) { raw ->
        dropDiacritics(MergeKey.normalizePerson(stripTrailingParenthetical(raw)))
    }

    /** One entry matched against one catalog card. */
    fun entryMatches(entry: CollectionEntry, book: GlobalSearchResult): Boolean =
        entryMatches(entry, book.title, book.author)

    /**
     * #701 (T3) — the same rule against a bare title/author pair.
     *
     * The achievements module reads the Медіатека from its own Room projection
     * (own entries plus their completion), not from catalog cards, and a second
     * copy of "author agreement, then the optional title" would let the two
     * answers drift. The card version above delegates here, so there is still
     * ONE matching rule.
     */
    fun entryMatches(entry: CollectionEntry, title: String, author: String): Boolean {
        if (entry.author.isBlank()) return false
        if (normalizeAuthor(author) != normalizeAuthor(entry.author)) return false
        val entryTitle = entry.title?.takeIf { it.isNotBlank() }
        if (entryTitle == null) return true // author-only fallback
        return normalizeTitle(title) == normalizeTitle(entryTitle)
    }

    /** Matches one collection against the catalog union. */
    fun match(collection: CollectionList, catalog: List<GlobalSearchResult>): MatchedCollection {
        return matchCollections(listOf(collection), catalog).single()
    }

    /** Matches every collection and drops the empty ones (block hiding). */
    fun matchAll(
        collections: List<CollectionList>,
        catalog: List<GlobalSearchResult>
    ): List<MatchedCollection> =
        matchCollections(collections, catalog).filter { it.books.isNotEmpty() }

    private class CollectionMatch(val collection: CollectionList) {
        val authors = mutableSetOf<String>()
        val titlesByAuthor = mutableMapOf<String, MutableMap<String, String?>>()
        val books = mutableListOf<GlobalSearchResult>()

        init {
            for (entry in collection.entries) {
                if (entry.author.isBlank()) continue
                val author = normalizeAuthor(entry.author)
                val title = entry.title?.takeIf { it.isNotBlank() }
                if (title == null) {
                    authors.add(author)
                } else {
                    val titles = titlesByAuthor.getOrPut(author) { mutableMapOf() }
                    val key = normalizeTitle(title)
                    if (titles[key] == null) titles[key] = entry.sourceCoverUrl
                }
            }
        }

        fun result() = MatchedCollection(collection.id, collection.name, collection.sourceNote, books)
    }

    private fun matchCollections(
        collections: List<CollectionList>,
        catalog: List<GlobalSearchResult>
    ): List<MatchedCollection> {
        if (collections.isEmpty()) return emptyList()
        // A single row cannot amortize an index; keep the direct entry rule.
        if (catalog.size <= 1) return collections.map { collection ->
            val books = catalog.mapNotNull { book ->
                val entries = collection.entries.filter { entryMatches(it, book) }
                if (entries.isEmpty()) return@mapNotNull null
                book.withCoverFallback(entries.firstNotNullOfOrNull { it.sourceCoverUrl })
            }
            MatchedCollection(collection.id, collection.name, collection.sourceNote, books)
        }
        val matches = collections.map(::CollectionMatch)
        if (matches.all { it.authors.isEmpty() && it.titlesByAuthor.isEmpty() }) {
            return matches.map { it.result() }
        }
        for (book in catalog) {
            val author = normalizeAuthor(book.author)
            // Fold a title only when a collection claims this author, and
            // reuse that fold across every collection in this invocation.
            var title: String? = null
            for (match in matches) {
                val titles = match.titlesByAuthor[author]
                if (titles == null) {
                    if (author in match.authors) match.books.add(book)
                    continue
                }
                val normalizedTitle = title ?: normalizeTitle(book.title).also { title = it }
                if (normalizedTitle in titles || author in match.authors) {
                    match.books.add(book.withCoverFallback(titles[normalizedTitle]))
                }
            }
        }
        return matches.map { it.result() }
    }

    private fun dropDiacritics(value: String): String {
        // NFKD only on NON-Cyrillic characters: Ukrainian ї/й/ё decompose
        // canonically (ї → і + combining diaeresis) and must NOT be folded —
        // «Енеїда» stays «Енеїда», «Гайдамаки» stays «Гайдамаки». Latin
        // accents (García → Garcia) and æ/œ/ß folds still apply.
        val sb = StringBuilder(value.length)
        for (ch in value) {
            if (ch in '\u0400'..'\u052F') {
                sb.append(ch) // Cyrillic blocks untouched
            } else {
                val decomposed = Normalizer.normalize(ch.toString(), Normalizer.Form.NFKD)
                for (d in decomposed) {
                    if (d.code !in 0x0300..0x036F) sb.append(d) // drop combining marks
                }
            }
        }
        return sb.toString()
    }

    /** Cuts one trailing parenthetical annotation group, repeatedly
     *  («Кобзар (повне видання) (т. 1)» → «Кобзар»). */
    private fun stripTrailingParenthetical(value: String): String {
        var result = value
        while (true) {
            val trimmed = result.trimEnd()
            val open = trimmed.lastIndexOf('(')
            if (open <= 0 || !trimmed.endsWith(')')) return trimmed
            result = trimmed.substring(0, open).trimEnd()
        }
    }
}

internal fun GlobalSearchResult.withCoverFallback(url: String?): GlobalSearchResult =
    if (coverImageUrl.isNullOrBlank() && !url.isNullOrBlank()) copy(coverImageUrl = url) else this
