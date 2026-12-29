package com.slukhayka.audiobooks.data.source

/**
 * Spec-10 T3 — the adapter seam of the multi-source catalog.
 *
 * One [SourceAdapter] per playable source (4read, sound-books.net,
 * audiobook-mp3.com/uk, lihtar.in.ua, …). Each adapter owns its parsing, so a
 * markup change in one source fails only that source's fixture tests (parser
 * seam). Outputs are normalized [SourceBook] / [SourceBookDetail] models; the
 * repository turns them into Work rows (with [com.slukhayka.audiobooks.data.merge.MergeKey]
 * dedup) and Source rows.
 */

/** A book card as any source catalogue/search returns it. */
data class SourceBook(
    val title: String,
    val author: String,
    val narrator: String = "",
    val url: String,
    val coverImageUrl: String? = null,
    val seriesTitle: String? = null,
    val seriesIndex: Int? = null,
    val genre: String = "",
    val totalDurationSeconds: Long = 0L,
    val sourceId: String,
    /**
     * BCP-47 content language of the narration (spec-45 #405), normalized via
     * [com.slukhayka.audiobooks.data.LanguageCode.normalize]; empty = unknown
     * (never guessed, never defaulted). A source whose whole catalogue speaks
     * one language does not repeat it per book — the write path falls back to
     * [SourceAdapter.contentLanguage].
     */
    val language: String = "",
    val description: String = ""
)

/**
 * #528 — one listener-opened genre/category page: its cards in page order and
 * the cursor of the NEXT page (null = the last page). A cursor is opaque to
 * the caller: it is whatever the source needs to ask for page 2.
 */
data class GenrePage(
    val books: List<SourceBook>,
    val nextCursor: String? = null
)

/** One chapter of a book as parsed from a source book page. */
data class SourceChapter(
    val title: String,
    val streamUrl: String,
    val durationSeconds: Long = 0L
)

/** A series (cycle) reference parsed from a source book page. */
data class SeriesRef(
    val name: String,
    /** Volume number when the page carries one; null when absent (never 0). */
    val position: Int? = null,
    val url: String? = null
)

/** One related-book card from a source page's "you may also like" section. */
data class RelatedBook(
    val title: String,
    val author: String = "",
    val url: String,
    val coverImageUrl: String? = null
)

/**
 * Full parse of a source book page (spec-14 T1): cover, ordered chapters and
 * the enriched profile — rating, genres, series, related books. Fields the
 * page does not provide are absent (null/empty), never fabricated.
 */
data class SourceBookDetail(
    val title: String,
    val author: String,
    val narrator: String = "",
    val url: String,
    val coverImageUrl: String? = null,
    /**
     * BCP-47 content language of this narration (spec-45 #405), normalized;
     * empty = unknown. Overrides [SourceAdapter.contentLanguage] when both
     * are set; a future mixed-language source emits it per page.
     */
    val language: String = "",
    val chapters: List<SourceChapter>,
    /** Real total duration from the page ("Триває:" / schema.org), null when absent. */
    val totalDurationSeconds: Long? = null,
    val rating: Double? = null,
    val genres: List<String> = emptyList(),
    val series: SeriesRef? = null,
    val related: List<RelatedBook> = emptyList(),
    /**
     * Spec-15 T5 — the page's own description blurb (og:description), for the
     * per-source detail blocks. Absent when the page carries none (or when the
     * og:description is not a description — lihtar renders its AUTHOR there,
     * so lihtar stays empty). Never fabricated.
     */
    val description: String = "",
    /**
     * Spec-40 #282 — the source page's visitors' comments, parsed by the SAME
     * request that produced this detail ([SourceAdapter.parseComments]).
     * Empty for sources without provable comments; never fabricated. They
     * ride the profile as-is — no separate store, no separate fetch.
     */
    val visitorComments: List<String> = emptyList()
)

/**
 * A playable source of the aggregator. `sourceId` is the stable id stored in
 * the `sources` table (spec-10 T1: `4read`, `soundbooks`, `audiobookmp3`,
 * `lihtar`, …).
 */
interface SourceAdapter {
    val sourceId: String

    /**
     * Optional budget for resolving a book, including polite gate waits and
     * multi-page playlists. Null uses the caller's ordinary short budget.
     * This is not the budget for starting already-resolved audio in Player.
     */
    val resolutionBudgetMs: Long? get() = null

    /**
     * Spec-45 (#405) — the BCP-47 content language of the source's catalogue
     * ("uk" for the six Ukrainian sources; "en" for the future LibriVox
     * adapter). One owner per source: individual [SourceBook]/[SourceBookDetail]
     * emissions may override it per book, but the write path defaults to this
     * property, so a source never has to tag every construction site. Empty =
     * unknown — the language facet stays blank and is never guessed.
     */
    val contentLanguage: String get() = ""

    /** Static transport capability used for source recommendation order. */
    val accessMode: SourceAccessMode get() = SourceAccessPolicy.modeFor(sourceId)

    /**
     * ADR-0040 — the politeness profile this adapter declares for one
     * request endpoint. The gate seam ([SourceGateFetcher]) reads the
     * declaration; features never classify requests or know the numbers. The
     * defaults follow the ADR: search is a listener action cached 24 h,
     * enumeration rides the TTL refresh lane (новинки 6 h, каталог 24 h), a
     * book page is a listener resolve with no cache (current truth — pages
     * are never served stale), covers are the lowest class. An adapter whose
     * reality differs overrides one endpoint (e.g. a session-bound source
     * whose feeds always re-enumerate declares a zero TTL).
     */
    fun requestProfile(endpoint: SourceEndpoint): SourceRequestProfile = when (endpoint) {
        SourceEndpoint.SEARCH ->
            SourceRequestProfile(SourceRequestClass.LISTENER_ACTION, SourceRequestProfile.SEARCH_TTL_MS)
        SourceEndpoint.NEW_FEED ->
            SourceRequestProfile(SourceRequestClass.TTL_REFRESH, SourceRequestProfile.NEW_FEED_TTL_MS)
        SourceEndpoint.CATALOG ->
            SourceRequestProfile(SourceRequestClass.TTL_REFRESH, SourceRequestProfile.CATALOG_TTL_MS)
        SourceEndpoint.BOOK_PAGE ->
            SourceRequestProfile(SourceRequestClass.LISTENER_ACTION, 0L)
        SourceEndpoint.COVER ->
            SourceRequestProfile(SourceRequestClass.COVER, 0L)
    }

    /**
     * Whether this adapter has a usable query endpoint. Feed-only adapters
     * declare false; an empty answer from a supported endpoint is an honest
     * miss, never a request to try a second endpoint.
     */
    val supportsSearch: Boolean get() = true

    /**
     * Best-effort site search. Failures propagate to the caller's partial
     * result status. Adapters without a query endpoint declare
     * [supportsSearch] false and discovery uses [fetchNew] instead.
     */
    suspend fun search(query: String): List<SourceBook>

    /** Parses a book page: title/author/cover and ordered chapter stream URLs. */
    suspend fun fetchBookPage(url: String): SourceBookDetail

    /** Recent additions of the source — the «Нове з кожного джерела» feed (T5). */
    suspend fun fetchNew(limit: Int = 20): List<SourceBook>

    /**
     * Spec-15 T1 — catalogue enumeration: a broad sample of the source's full
     * catalogue (category/genre pages where the source has them), feeding the
     * unified «Увесь каталог» union on Огляд. Defaults to [fetchNew] so
     * sources without dedicated category enumeration still participate; 4read
     * is not part of the union (its catalogue is natively browsed — spec #8
     * sections).
     */
    suspend fun fetchCatalog(limit: Int = 40): List<SourceBook> = fetchNew(limit)

    /**
     * #527/#528 — ONE listener-chosen genre/category page plus the CURSOR of
     * the next one: exactly one request for exactly the page the listener
     * opened. The next page is a SEPARATE action (`fetchGenrePage(path, cursor)`)
     * and rides the source's pacing, so pagination is a paced cursor, never an
     * implicit walk. The default is an honest empty for sources with no door.
     */
    suspend fun fetchGenrePage(
        genrePath: String,
        cursor: String? = null,
        limit: Int = 40
    ): GenrePage = GenrePage(emptyList())

    /**
     * WebView-pattern sources (spec-13): discovery only works through the
     * live browser session (Cloudflare). The feed pipeline turns an
     * absent/stale session into a «відкрити джерело, щоб оновити» CTA row
     * instead of silently dropping the source.
     */
    val sessionBound: Boolean get() = false

    /**
     * ADR-0006 — captured-page import capability: builds the book detail from
     * HTML captured in the live WebView session (past the Cloudflare
     * challenge), resolving playlist/iframe content through the adapter's own
     * transport. The default is "not mine" — null — so only WebView-pattern
     * sources support the door and NO import door has to downcast to a
     * concrete adapter: a future WebView-pattern source works through the
     * same door with no changes outside its adapter. One name across
     * adapters (4read + sluhay override it); null also covers an unparseable
     * page — the doors surface "nothing playable".
     */
    suspend fun parseCapturedPage(html: String, url: String): SourceBookDetail? = null

    /**
     * Spec-40 (#282) — visitors' comments of the source book page, in page
     * order. The default is "none" — empty — so sources without provable
     * comments cost nothing and no consumer has to downcast to a concrete
     * adapter (the [parseCapturedPage] pattern). Only a source whose live
     * pages demonstrably carry comments overrides it; the texts are plain
     * trimmed strings bounded by each override's own limits.
     */
    suspend fun parseComments(html: String): List<String> = emptyList()

    /**
     * The stable Work id for [url], produced in exactly this one place
     * (spec-14 T5): no import door derives ids itself. The default is the
     * generic "<sourceId>-<slug>" scheme; sources with a catalogue slug
     * scheme (4read → "4read-slug") override it.
     */
    fun bookId(url: String): String {
        val slug = url.substringAfterLast('/').substringBefore('?')
            .removeSuffix(".html")
            .removeSuffix(".m3u")
            .ifBlank { "book-${urlIdSuffix(url)}" }
        return "$sourceId-$slug"
    }
}

/**
 * #814 — the deterministic id suffix for a URL whose last path segment is
 * unusable (a landing/series link ending in "/", or one carrying only a
 * query). The former `System.currentTimeMillis()` fallback was the opposite
 * of the stable-Work-id contract: it minted a NEW Work on every call, so the
 * same page could never merge with itself — one more way a source invented
 * an identity instead of owning one. `String.hashCode` is specified and
 * stable across runs, which is exactly the stability this needs; a hash
 * collision between two slug-less URLs of one source is a far smaller harm
 * than the same URL never merging.
 */
private fun urlIdSuffix(url: String): String = url.hashCode().toUInt().toString(16)
