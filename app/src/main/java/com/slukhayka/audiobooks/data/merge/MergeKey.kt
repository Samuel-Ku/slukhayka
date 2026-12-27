package com.slukhayka.audiobooks.data.merge

import com.slukhayka.audiobooks.data.metadata.MetadataAssertions
import com.slukhayka.audiobooks.data.metadata.NormalizationMemo
import com.slukhayka.audiobooks.data.source.decodeEntities
import java.util.Locale

/**
 * Spec-10 T2 + ADR-0010 — the Work-level dedup key of the multi-source
 * catalog.
 *
 * A book imported from two different sources is the same Work when its
 * normalized (title + author) key matches. The narrator is NOT part of the
 * Work identity: it distinguishes EDITIONS (renditions) of the same Work, so
 * two different narrations of the same text are ONE Work with TWO Editions,
 * never two Works (ADR-0010). The Edition id carries the narrator
 * ([EditionId.forBook]), so incompatible narrations still never share
 * listening state (ADR-0001) even though they share the Work.
 *
 * The normalization reuses the approach validated in the enrichment spike
 * (wayfinder #43 / Google Books + OpenLibrary matcher): lowercase, strip
 * punctuation, collapse whitespace, and cut subtitles after ':' / '—' / '–'.
 *
 * Spec-27 (#184) BUG-002 — the SAME curated SEO scrub the write paths apply
 * runs BEFORE the key is computed, and a trailing ` - ` segment (a site /
 * brand / author suffix — «Трохи ненависті - АудіоКниги Українською») is
 * cut like the ':' / '—' subtitles. The raw page title and the clean title
 * therefore produce the SAME key and merge into one Work instead of spawning
 * a second library card. One normalization seam, shared with the write
 * paths (ADR-0004) — the historical migrations and every future write agree.
 * Pure JVM so the merge rule is unit-testable without Android.
 */
object MergeKey {

    /**
     * #1589 — the punctuation folds are STATIC. Compiling them per call was the
     * `Pattern.compile` the #1570 blocked stack caught under
     * `MergeKey.normalize`; the patterns never change, so they are compiled once.
     */
    private val NON_TEXT = Regex("[^\\p{L}\\p{N} ]")
    private val WHITESPACE_RUNS = Regex("\\s+")

    /**
     * #1589 — repeats are a map lookup. The achievements pass normalizes the
     * same titles/authors on every Room invalidation; the rule is pure, so the
     * memo cannot answer differently. See [NormalizationMemo].
     */
    private val titleMemo = NormalizationMemo()
    private val personMemo = NormalizationMemo()

    /** Normalizes a title for comparison: lowercases, strips a subtitle. */
    fun normalizeTitle(title: String): String = titleMemo.normalized(title) { raw ->
        // Spec-27 BUG-002: the SEO scrub first — a raw page title with a
        // curated suffix («Трохи ненависті - АудіоКниги Українською») is
        // already clean when the subtitle cuts below run.
        val scrubbed = MetadataAssertions.normalizeTitle(raw)
        val withoutSubtitle = scrubbed
            .substringBefore(':')
            .substringBefore('—')
            .substringBefore('–')
            .substringBefore(" - ")
        normalize(withoutSubtitle)
    }

    /**
     * Normalizes an author or narrator name for comparison. The shared entity
     * decode runs FIRST, exactly as it does for the title (#964): the key is
     * computed from the RAW claim upstream, so a name still carrying
     * `&#x27;` would otherwise survive punctuation stripping as the spurious
     * token `x27` and split one person's identity across two keys.
     */
    fun normalizePerson(name: String): String = personMemo.normalized(name) { raw ->
        normalize(decodeEntities(raw))
    }

    /**
     * The merge key of a book: `normalizedTitle|normalizedAuthor`. The
     * narrator is deliberately NOT here — it is an Edition property
     * (ADR-0010), so every narration of the same text shares this Work key.
     * Blank when nothing usable is present (never merged).
     */
    fun keyFor(title: String, author: String): String {
        val normalizedTitle = normalizeTitle(title)
        val normalizedAuthor = normalizePerson(author)
        if (normalizedTitle.isBlank() || normalizedAuthor.isBlank()) return ""
        return "$normalizedTitle|$normalizedAuthor"
    }

    /**
     * A source explicitly naming the title prefix as its series distinguishes
     * the volume after the separator. Keep the legacy key otherwise, including
     * rendition annotations such as «Кобзар: повна збірка». Historical migrations
     * continue to use [keyFor], without reinterpreting stored listening state.
     */
    fun catalogKeyFor(title: String, author: String, seriesTitle: String?): String {
        val legacy = keyFor(title, author)
        if (legacy.isBlank() || seriesTitle.isNullOrBlank()) return legacy
        val clean = MetadataAssertions.normalizeTitle(title)
        val separator = SERIES_SEPARATOR.find(clean) ?: return legacy
        val stem = normalize(clean.substring(0, separator.range.first))
        val volume = normalize(clean.substring(separator.range.last + 1))
        if (stem.isBlank() || volume.isBlank() || stem != normalize(MetadataAssertions.normalizeTitle(seriesTitle))) {
            return legacy
        }
        return "${normalize(clean.replace(SERIES_SEPARATOR, " "))}|${normalizePerson(author)}"
    }

    private val SERIES_SEPARATOR = Regex(":|\\s+[—–-]\\s+")

    private fun normalize(input: String): String =
        input
            .trim()
            .lowercase(Locale.ROOT)
            // Keep letters, digits and spaces; drop everything else (incl. ' і ' variants).
            .replace(NON_TEXT, "")
            .replace(WHITESPACE_RUNS, " ")
            .trim()
}
