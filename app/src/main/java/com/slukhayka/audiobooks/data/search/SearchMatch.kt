package com.slukhayka.audiobooks.data.search

import com.slukhayka.audiobooks.data.merge.SlugMatch

/** Query-time interpretation of existing index fields; no second index or guessed metadata. */
internal object SearchMatch {
    data class Result(val rank: Int, val correction: String? = null)

    // Only the FTS candidate expression is capped. Validate every token before hydration.
    fun tokens(query: String): List<String> = SearchIndexNormalize.searchableTitleField(query)
        .split(' ').filter { it.isNotBlank() }

    private val keyboard = "qwertyuiop[]asdfghjkl;'zxcvbnm,.".zip("йцукенгшщзхїфівапролджєячсмитьбю").toMap()

    fun alternate(query: String): String? {
        val raw = query.trim().lowercase()
        if (raw.length !in 4..128 || raw.none { it in 'a'..'z' } ||
            raw.any { it !in keyboard && it != ' ' }) return null
        return raw.map { keyboard[it] ?: it }.joinToString("")
    }

    fun match(query: String, title: String, author: String, series: String, narrator: String): Result? {
        val fields = listOf(
            SearchIndexNormalize.searchableTitleField(title), SearchIndexNormalize.personField(author),
            SearchIndexNormalize.searchableTitleField(series), SearchIndexNormalize.personField(narrator)
        )
        return matchNormalized(tokens(query), fields) ?: alternate(query)?.let { mapped ->
            alternativeMatch(tokens(mapped), fields)
        }
    }

    fun alternativeMatch(tokens: List<String>, fields: List<String>, words: List<String>? = null): Result? {
        val result = matchNormalized(tokens, fields, words) ?: return null
        if (result.correction != null) return null
        return Result(result.rank + 24, tokens.joinToString(" "))
    }

    fun matchIndexed(queryTokens: List<String>, title: String, author: String, series: String, narrator: String): Result? =
        matchNormalized(queryTokens, listOf(title, author, series, SearchIndexNormalize.personField(narrator)))

    fun matchesAnyToken(queryTokens: List<String>, narrator: String): Boolean {
        val words = SearchIndexNormalize.personField(narrator).split(' ')
        return queryTokens.any { token -> words.any { word ->
            word.startsWith(token) || transliteratedPrefix(token, word) || (token.length >= 3 && oneEditPrefix(token, word))
        } }
    }

    fun matchNormalized(
        queryTokens: List<String>,
        fields: List<String>,
        preparedWords: List<String>? = null,
        latinPrefixes: MutableMap<String, Boolean>? = null
    ): Result? {
        if (queryTokens.isEmpty()) return null
        val words = preparedWords ?: fields.flatMap { it.split(' ') }
        val corrected = queryTokens.toMutableList()
        var edits = 0
        var transliterated = false
        var fragment = false
        var substitutions = false
        // A short Latin word is meaningful only beside a proven Cyrillic transliteration.
        val phraseTransliteration = queryTokens.size > 1 &&
            queryTokens.any { it.length in 1..3 && latinTransliterationToken(it, 1) } &&
            queryTokens.any { anchor ->
                latinTransliterationToken(anchor) && !words.any { it.startsWith(anchor) } &&
                    words.any { transliteratedPrefix(anchor, it) }
            }
        for ((i, token) in queryTokens.withIndex()) {
            if (words.any { it.startsWith(token) }) continue
            if (token.length >= 4 && token.none(Char::isDigit) && words.any { token in it }) {
                fragment = true
                continue
            }
            if (queryTokens.size > 1 && fields[1].contains(queryTokens.joinToString(""))) {
                return Result(3)
            }
            val latinMatch = if (latinTransliterationToken(token, if (phraseTransliteration) 1 else 4)) {
                words.firstOrNull { word ->
                    // Only shared across rows of a single-token query.
                    latinPrefixes?.get(word) ?: transliteratedPrefix(token, word, phraseTransliteration).also {
                        if (latinPrefixes != null && latinPrefixes.size < 4096) latinPrefixes[word] = it
                    }
                }
            } else null
            if (latinMatch != null) {
                corrected[i] = latinMatch
                transliterated = true
                continue
            }
            if (token.length < 3 || ++edits > 1) return null
            corrected[i] = words.firstOrNull { oneEditPrefix(token, it) } ?: run {
                // A full word with a shared first letter and exactly two substitutions.
                // Never expand a short token, a number, or a partial word this way.
                if (token.length !in 6..64 || !token.all(Char::isLetter)) return null
                substitutions = true
                words.firstOrNull { word ->
                    word.length == token.length && word.first() == token.first() && word.all(Char::isLetter) &&
                        token.indices.count { word[it] != token[it] } == 2
                } ?: return null
            }
        }
        val normalizedQuery = queryTokens.joinToString(" ")
        if (edits == 0 && !transliterated && fields[0] == normalizedQuery) return Result(0)
        val matchedTokens = if (edits == 0 && !transliterated) queryTokens else corrected
        val fieldIndex = fields.indexOfFirst { field ->
            val fieldWords = field.split(' ')
            matchedTokens.all { token -> fieldWords.any { it.startsWith(token) || (fragment && token.length >= 4 && token in it) } }
        }
        // A corrected title is more useful than a coincidental author prefix;
        // exact titles and direct title-prefix matches always remain first.
        val rank = when (fieldIndex) {
            0 -> if (edits == 0) 1 else 2
            1 -> if (edits == 0) 3 else 4
            2 -> if (edits == 0) 5 else 6
            3 -> if (edits == 0) 7 else 8
            else -> if (edits == 0) 9 else 10
        }
        return Result(rank + when { substitutions -> 22; transliterated -> 11; fragment -> 1; else -> 0 },
            corrected.joinToString(" ").takeIf { edits > 0 || transliterated })
    }

    private fun transliteratedPrefix(token: String, word: String, phrase: Boolean = false): Boolean =
        latinTransliterationToken(token, if (phrase) 1 else 4) && word.any { it in 'а'..'я' || it in "іїєґ" } &&
            (if (token.length < 4) token in SlugMatch.variants(word) else SlugMatch.hasVariantPrefix(word, token))

    internal fun latinTransliterationToken(token: String, minimumLength: Int = 4): Boolean =
        token.length in minimumLength..128 && token !in latinOperators && token.all { it in 'a'..'z' }

    private val latinOperators = setOf("and", "or", "not", "near")

    /** Bounded inverse of the slug alphabet; acceptance still uses forward variants. */
    fun cyrillicCandidates(token: String, phrase: Boolean = false): List<String> {
        if (!latinTransliterationToken(token, if (phrase) 1 else 4)) return emptyList()
        // Each suffix retains at most eight paths, so ambiguous letters cannot
        // create a cartesian explosion before the final candidate cap.
        val suffixes = Array(token.length + 1) { emptyList<String>() }
        suffixes[token.length] = listOf("")
        for (offset in token.lastIndex downTo 0) {
            val candidates = linkedSetOf<String>()
            if (token[offset] == 'i' && offset > 0 && token[offset - 1] in "aeiou") {
                suffixes[offset + 1].take(2).forEach { candidates += "й" + it }
            }
            for ((latin, cyrillic) in cyrillicForms) {
                if (!token.startsWith(latin, offset)) continue
                for (suffix in suffixes[offset + latin.length]) {
                    candidates += cyrillic + suffix
                    if (candidates.size == 8) break
                }
                if (candidates.size == 8) break
            }
            suffixes[offset] = candidates.toList()
        }
        return suffixes[0]
    }

    private val cyrillicForms = "абвгґдеєжзіиїйклмнопрстуфхцчшщюя".flatMap { letter ->
        SlugMatch.variants(letter.toString()).filter { it.isNotEmpty() }.map { it to letter }
    }.sortedByDescending { it.first.length }

    /** A listener can mistype a prefix before finishing the indexed word. */
    private fun oneEditPrefix(token: String, word: String): Boolean =
        if (token.any(Char::isDigit) || word.any(Char::isDigit)) false
        else if (token.length < 5) oneEdit(token, word)
        else (token.length - 1..token.length + 1).any { length ->
            length > 0 && length <= word.length && oneEdit(token, word, length)
        }

    /** At most one insertion, deletion, substitution or adjacent transposition. */
    private fun oneEdit(a: String, b: String, length: Int = b.length): Boolean {
        if (kotlin.math.abs(a.length - length) > 1) return false
        var i = 0
        while (i < minOf(a.length, length) && a[i] == b[i]) i++
        return when {
            a.length < length -> a.regionMatches(i, b, i + 1, a.length - i)
            a.length > length -> a.regionMatches(i + 1, b, i, length - i)
            i == length -> false
            a.regionMatches(i + 1, b, i + 1, length - i - 1) -> true
            i + 1 < length && a[i] == b[i + 1] && a[i + 1] == b[i] ->
                a.regionMatches(i + 2, b, i + 2, length - i - 2)
            else -> false
        }
    }

    /** One edit affects at most two chunks; at least one of three survives. */
    fun anchors(query: String): List<String>? {
        val longest = tokens(query).filter { it.length >= 3 }.maxByOrNull { it.length } ?: return null
        val first = longest.length / 3
        val second = longest.length * 2 / 3
        return listOf(longest.substring(0, first), longest.substring(first, second), longest.substring(second))
            .map { "%$it%" }
    }
}
