package com.slukhayka.audiobooks.data.search

import com.slukhayka.audiobooks.data.collections.CollectionMatcher
import com.slukhayka.audiobooks.data.metadata.MetadataAssertions

/**
 * Normalization for the local search index (#822, #823).
 *
 * Both sides retain the searchable title, including volume names after a
 * colon, dash or parentheses. Parentheses are search separators, not an
 * instruction to discard annotation words. Identity and person folds stay separate.
 * The write side and MATCH query share this fold.
 *
 * Pure JVM: no Android, no Room — unit-tested without Robolectric.
 */
object SearchIndexNormalize {

    /** Fold of a title-like field (Work title, series title). */
    fun titleField(text: String?): String =
        if (text.isNullOrBlank()) "" else CollectionMatcher.normalizeAuthor(
            MetadataAssertions.normalizeTitle(text).replace('(', ' ').replace(')', ' ')
        )

    /** Existing title-claim comparison used by volume identity retention, not search. */
    internal fun titleIdentityField(text: String?): String =
        if (text.isNullOrBlank()) "" else CollectionMatcher.normalizeAuthor(MetadataAssertions.normalizeTitle(text))

    /** Fold of a person-like field (author, narrator). */
    fun personField(text: String?): String =
        if (text.isNullOrBlank()) "" else CollectionMatcher.normalizeAuthor(text)

    /**
     * Builds the FTS4 MATCH expression for a raw listener query: every token
     * becomes a BARE prefix term (`tok*`), so partial input matches from the
     * first keystrokes. Bare, never quoted: a quoted `"tok"*` does NOT
     * prefix-match (verified against SQLite — the quoted star matches
     * nothing, the bare star matches).
     *
     * Latin tokens of four or more letters also try bounded Cyrillic candidates in
     * the same MATCH expression. SearchMatch checks the forward transliteration
     * before accepting that candidate, and keeps direct matches first.
     *
     * The fold keeps only letters, digits and spaces, so a bare token can
     * never break out of the MATCH string — except the four FTS operator
     * words (AND/OR/NOT/NEAR), which stay quoted-exact without the star.
     * Returns null when nothing searchable remains (the caller reads no
     * index then).
     */
    fun matchQuery(query: String, maxTokens: Int = 10): String? {
        val tokens = titleField(query)
            .split(' ')
            .filter { it.isNotBlank() }
            .take(maxTokens.coerceIn(1, 10))
        if (tokens.isEmpty()) return null
        val uniqueTokens = tokens.distinct()
        val candidatesByToken = uniqueTokens.associateWith {
            if (SearchMatch.latinTransliterationToken(it)) SearchMatch.cyrillicCandidates(it) else emptyList()
        }
        val phraseTransliteration = tokens.size > 1 &&
            tokens.any { it.length in 1..3 && SearchMatch.latinTransliterationToken(it, 1) } &&
            candidatesByToken.values.any { it.isNotEmpty() }
        val shortCandidates = if (phraseTransliteration) uniqueTokens
            .filter { it.length in 1..3 && SearchMatch.latinTransliterationToken(it, 1) }
            .associateWith { SearchMatch.cyrillicCandidates(it, phrase = true) } else emptyMap()
        return tokens.joinToString(" ") { token ->
            if (token in FTS_OPERATORS) "\"$token\""
            else {
                val candidates = shortCandidates[token] ?: candidatesByToken.getValue(token)
                if (candidates.isEmpty()) "$token*"
                else (listOf(token) + candidates).joinToString(" OR ", "(", ")") {
                    if (token.length < 4 && it != token) it else "$it*"
                }
            }
        }
    }

    private val FTS_OPERATORS = setOf("and", "or", "not", "near")

    /**
     * Rank of one folded (title, author) pair against the folded query: an
     * exact title is the rendition the listener named (0), a title/author
     * prefix is the likely completion (1), anything else keeps its MATCH
     * order (2). The sort using this rank MUST be stable — rank ties keep
     * the index insertion order.
     */
    fun rankMatch(foldedTitle: String, foldedAuthor: String, foldedQuery: String): Int {
        if (foldedTitle.isBlank() || foldedQuery.isBlank()) return 2
        if (foldedTitle == foldedQuery) return 0
        if (foldedTitle.startsWith(foldedQuery) || foldedAuthor.startsWith(foldedQuery)) return 1
        return 2
    }
}
