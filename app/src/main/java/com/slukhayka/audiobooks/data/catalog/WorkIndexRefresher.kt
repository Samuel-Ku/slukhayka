package com.slukhayka.audiobooks.data.catalog

import com.slukhayka.audiobooks.data.merge.MergeKey
import com.slukhayka.audiobooks.data.source.HttpFetcher
import com.slukhayka.audiobooks.data.source.SourceAccessMode
import com.slukhayka.audiobooks.data.source.SourceAccessPolicy
import com.slukhayka.audiobooks.data.source.SourceBook
import com.slukhayka.audiobooks.data.source.SourceCookieProvider
import com.slukhayka.audiobooks.data.source.SourceRequestClass
import com.slukhayka.audiobooks.data.source.cookieHeadersFor
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Spec-49 follow-up (2026-09-10) — the Work index refresher, layer B: every
 * enumerated source contributes its book URLs to one local [CatalogWorkIndex],
 * refreshed under the catalog TTL through the Source Request Gate as
 * BACKGROUND traffic.
 *
 * Two carriers:
 * - **Sitemaps** (measured 2026-09-10 / 2026-09-11): audiobook.co.ua publishes
 *   2 193 book URLs over three post-sitemaps; chytaylo.com.ua publishes
 *   `/books/<slug>` in one; sluhay.com publishes 5 826 book URLs in
 *   `news_pages.xml`. URL slugs only, no page fetches; matched by
 *   [com.slukhayka.audiobooks.data.merge.SlugMatch]. A session-bound sitemap
 *   reads the live WebView cookie through [cookieProvider] and contributes
 *   nothing without it.
 * - **Catalogue cards** through the adapters' own `fetchCatalog` for sources
 *   that expose no book sitemap (knigi-online, sound-books, sluhayua): real
 *   title/author pairs arrive, so the entry carries the exact [MergeKey] and
 *   matches without transliteration heuristics.
 *
 * The built index is persisted through [store] so a launch inside the TTL
 * serves lookups without a single sitemap request. #526 — the sitemap lane's
 * TTL is a WEEK ([SitemapPolicy.SITEMAP_TTL_MS]): a URL inventory moves
 * slowly, and the parsed document is bounded, canonicalized and
 * host-allowlisted by [SitemapParser]. Best-effort by contract: a failing,
 * malformed or oversized carrier contributes nothing and never touches the
 * previous index; one refresh runs at a time.
 */
class WorkIndexRefresher(
    private val fetcher: HttpFetcher,
    private val store: WorkIndexStore? = null,
    /** Catalogue-card carriers keyed by source id (their adapters' fetchCatalog). */
    private val cardSources: Map<String, CardSource> = emptyMap(),
    /**
     * Spec-42 #427 — the ONE shared host-aware session cookie provider. A
     * session-bound sitemap (sluhay.com sits behind Cloudflare) answers only
     * with the live WebView session's cookies; without them the fetch is a
     * best-effort miss and the carrier contributes nothing. Direct-source
     * sitemaps read "" here and stay cookie-free. Per grill 2026-09-11
     * (#725) this fetch is ADR-0039 §8 session traffic: at most one request
     * per source per catalog TTL, host-scoped, no tokens.
     */
    private val cookieProvider: SourceCookieProvider = NO_COOKIES,
    /** #526 — persisted ETag/Last-Modified validators of the sitemap lane. */
    private val validatorStore: SitemapValidatorStore? = null,
    private val clock: () -> Long = System::currentTimeMillis,
    private val ttlMillis: Long = SitemapPolicy.SITEMAP_TTL_MS,
    private val cardLimit: Int = DEFAULT_CARD_LIMIT
) {

    @Volatile
    private var current: CatalogWorkIndex? = null

    @Volatile
    private var refreshedAtMs: Long = 0L

    /** Guards the one-time store read across concurrent refreshes. */
    private val storeRead = java.util.concurrent.atomic.AtomicBoolean(false)

    /** Single-flight: concurrent refreshes never double-fetch a sitemap. */
    private val refreshMutex = Mutex()

    fun lookup(title: String, author: String): CatalogIndexEntry? = current?.lookup(title, author)

    /**
     * #526 — the bounded candidate list of one explicit action: at most three
     * canonical URLs, all of the SAME source as the best match, exact
     * MergeKey hits first. Reading the index makes no request at all.
     */
    fun candidates(
        title: String,
        author: String,
        limit: Int = CatalogWorkIndex.MAX_CANDIDATES
    ): List<CatalogIndexEntry> = current?.candidates(title, author, limit).orEmpty()

    /**
     * Refreshes when the in-memory or persisted index is absent or older
     * than the TTL (or when [force]). Returns the served index, or null when
     * nothing was ever built.
     */
    suspend fun refreshIfStale(force: Boolean = false): CatalogWorkIndex? {
        val existing = current
        if (!force && existing != null && clock() - refreshedAtMs < ttlMillis) return existing

        return refreshMutex.withLock {
            val inside = current
            if (!force && inside != null && clock() - refreshedAtMs < ttlMillis) return@withLock inside

            if (storeRead.compareAndSet(false, true)) {
                store?.load()?.let { persisted ->
                    current = CatalogWorkIndex(persisted.entries.filter(::isPublicDirect))
                    refreshedAtMs = persisted.refreshedAtMs
                }
            }
            val persistedNow = current
            if (!force && persistedNow != null && clock() - refreshedAtMs < ttlMillis) {
                return@withLock persistedNow
            }

            val sitemap = sitemapEntries()
            val cards = cardEntries()
            val entries = buildList {
                addAll(sitemap)
                addAll(cards)
            }.distinctBy { it.sourceId to it.url }

            if (entries.isEmpty() && current == null) return@withLock null
            val built = CatalogWorkIndex(entries)
            val builtAt = clock()
            current = built
            refreshedAtMs = builtAt
            store?.save(PersistedWorkIndex(entries.filter(::isPublicDirect), builtAt))
            built
        }
    }

    // Bounded by the same parsed inventories as current; no session data is persisted.
    private val sitemapCarrierEntries = mutableMapOf<String, List<CatalogIndexEntry>>()

    private suspend fun sitemapEntries(): List<CatalogIndexEntry> {
        val validators = validatorStore?.load().orEmpty()
        val nextValidators = mutableMapOf<String, SitemapValidator>()
        val entries = mutableListOf<CatalogIndexEntry>()
        for ((sourceId, spec) in SITEMAP_SPECS) {
            var unknownCarrier = false
            var authoritativeInventory = false
            val unknownNotModified = mutableSetOf<String>()
            fun reuseCarrier(url: String, publicOnly: Boolean) {
                val previous = sitemapCarrierEntries[url]
                if (previous != null) entries += if (publicOnly) previous.filter(::isPublicDirect) else previous
                else unknownCarrier = true
            }
            for (sitemapUrl in spec.sitemapUrls) {
                // Spec-42 #427 — just-in-time, host-aware: a session-bound
                // sitemap carries the concrete URL's own cookie, never another
                // host's; no cookie means no Cookie header at all.
                val headers = cookieProvider.cookieHeadersFor(sitemapUrl)
                // A validator is useful only with the inventory it validates.
                // Legacy multi-carrier snapshots cannot identify that inventory.
                val known = validators[sitemapUrl]?.takeIf {
                    sitemapCarrierEntries.containsKey(sitemapUrl) ||
                        (spec.sitemapUrls.size == 1 && current?.entriesFor(sourceId).orEmpty().any(::isPublicDirect))
                }
                val response = fetcher.getTextConditional(
                    sitemapUrl,
                    headers,
                    known?.etag,
                    known?.lastModified
                )
                if (response.status == HTTP_NOT_MODIFIED) {
                    known?.let { nextValidators[sitemapUrl] = it }
                    if (sitemapUrl !in sitemapCarrierEntries) unknownNotModified += sitemapUrl
                    reuseCarrier(sitemapUrl, publicOnly = false)
                    continue
                }
                if (response.status == 404 || response.status == 410) {
                    authoritativeInventory = true
                    sitemapCarrierEntries.remove(sitemapUrl)
                    continue
                }
                if (response.status !in 200..299 || response.body.isBlank()) {
                    reuseCarrier(sitemapUrl, publicOnly = true)
                    known?.let { nextValidators[sitemapUrl] = it }
                    continue
                }
                // #526 — bounded, canonicalized, host-allowlisted. An
                // oversized or malformed document contributes nothing here;
                // the previous good index is never erased.
                val document = response.body.trim().removePrefix("\uFEFF").trim()
                val parsed = if (document.length <= SitemapPolicy.MAX_BYTES && isSitemapDocument(document)) {
                    SitemapParser.parse(document, spec.accept)
                } else null
                if (parsed == null) {
                    reuseCarrier(sitemapUrl, publicOnly = true)
                    known?.let { nextValidators[sitemapUrl] = it }
                    continue
                }
                response.etag?.takeIf { it.isNotBlank() }?.let { etag ->
                    nextValidators[sitemapUrl] = SitemapValidator(etag, response.lastModified)
                }
                authoritativeInventory = true
                val carrierEntries = mutableListOf<CatalogIndexEntry>()
                for (entry in parsed) {
                    val slug = spec.slugOf(entry.canonicalUrl).trim()
                    if (slug.isBlank()) continue
                    carrierEntries += CatalogIndexEntry(sourceId = sourceId, url = entry.url, slug = slug)
                }
                sitemapCarrierEntries[sitemapUrl] = carrierEntries
                entries += carrierEntries
            }
            // Legacy persisted indexes lack carrier ownership. Mixed multi-carrier
            // responses cannot safely restore them after an authoritative change.
            val reusableAggregate = current?.entriesFor(sourceId).orEmpty().filter(::isPublicDirect)
            val restoreAggregate = unknownCarrier && (spec.sitemapUrls.size == 1 || !authoritativeInventory)
            if (restoreAggregate) entries += reusableAggregate
            if (!restoreAggregate || reusableAggregate.isEmpty()) unknownNotModified.forEach { nextValidators.remove(it) }
        }
        validatorStore?.save(nextValidators)
        return entries
    }

    private fun isPublicDirect(entry: CatalogIndexEntry): Boolean =
        SourceAccessPolicy.modeFor(entry.sourceId) == SourceAccessMode.DIRECT

    /** A source's catalogue-card enumeration — its adapter's `fetchCatalog`. */
    fun interface CardSource {
        suspend fun catalog(limit: Int): List<SourceBook>
    }

    private suspend fun cardEntries(): List<CatalogIndexEntry> = buildList {
        for ((sourceId, fetchCatalog) in cardSources) {
            val observation = runCatching {
                com.slukhayka.audiobooks.data.source.SourceRequestStatus.observe { fetchCatalog.catalog(cardLimit) }
            }.getOrElse {
                if (it is kotlinx.coroutines.CancellationException) throw it
                addAll(current?.entriesFor(sourceId).orEmpty().filter(::isPublicDirect))
                null
            }
            val authoritativeGone = observation?.let { it.entireRequestGone && it.value.isEmpty() } == true
            if (observation?.incomplete == true && !authoritativeGone) {
                addAll(current?.entriesFor(sourceId).orEmpty().filter(::isPublicDirect))
            }
            for (book in observation?.value.orEmpty()) {
                if (book.url.isBlank()) continue
                add(
                    CatalogIndexEntry(
                        sourceId = sourceId,
                        url = book.url,
                        slug = "",
                        mergeKey = MergeKey.keyFor(book.title, book.author)
                    )
                )
            }
        }
    }

    companion object {

        /** Parse the entire XML without schemas, DTDs or any external entity access. */
        private fun isSitemapDocument(document: String): Boolean = try {
            var rootSeen = false
            val handler = object : org.xml.sax.ext.DefaultHandler2() {
                override fun startElement(uri: String?, localName: String?, qName: String?, attributes: org.xml.sax.Attributes?) {
                    if (!rootSeen) {
                        if (localName != "urlset" && localName != "sitemapindex") {
                            throw org.xml.sax.SAXException("Not a sitemap root")
                        }
                        rootSeen = true
                    }
                }
                override fun startDTD(name: String?, publicId: String?, systemId: String?) {
                    throw org.xml.sax.SAXException("Sitemap DTDs are disabled")
                }
                override fun resolveEntity(publicId: String?, systemId: String?): org.xml.sax.InputSource {
                    throw org.xml.sax.SAXException("External sitemap entities are disabled")
                }
                override fun resolveEntity(name: String?, publicId: String?, baseURI: String?, systemId: String?): org.xml.sax.InputSource {
                    throw org.xml.sax.SAXException("External sitemap entities are disabled")
                }
                override fun error(exception: org.xml.sax.SAXParseException) { throw exception }
                override fun fatalError(exception: org.xml.sax.SAXParseException) { throw exception }
            }
            val factory = javax.xml.parsers.SAXParserFactory.newInstance().apply {
                isNamespaceAware = true
                isValidating = false
            }
            val reader = factory.newSAXParser().xmlReader
            // Expat and JVM parsers differ in optional feature support. The
            // mandatory lexical handler rejects every DTD, and the resolver
            // rejects every external lookup even if an optional flag is absent.
            for (feature in listOf("http://xml.org/sax/features/external-general-entities",
                "http://xml.org/sax/features/external-parameter-entities",
                "http://apache.org/xml/features/nonvalidating/load-external-dtd")) {
                runCatching { reader.setFeature(feature, false) }
            }
            runCatching { reader.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
            reader.setProperty("http://xml.org/sax/properties/lexical-handler", handler)
            reader.contentHandler = handler
            reader.errorHandler = handler
            reader.entityResolver = handler
            reader.parse(org.xml.sax.InputSource(java.io.StringReader(document)))
            rootSeen
        } catch (_: Exception) {
            false
        }

        /** Bounded: the index is a discovery shortcut, not a full crawl. */
        const val DEFAULT_CARD_LIMIT = 100

        /** #526 — the sitemap's own "nothing changed" answer. */
        private const val HTTP_NOT_MODIFIED = 304

        /**
         * One source's sitemap URLs, the book-URL filter, and how the URL maps
         * to the slug matching runs on (a source may prefix its slugs with a
         * section marker that is not part of the Work identity).
         */
        data class SitemapSpec(
            val sitemapUrls: List<String>,
            val slugOf: (canonicalUrl: String) -> String = { it.substringAfterLast('/') },
            val accept: (path: String) -> Boolean
        )

        /**
         * The measured carriers: co.ua posts are all book pages; chytaylo
         * keeps its books under `/books/`; sluhay.com publishes 5 826 book
         * URLs in `news_pages.xml` (the only child sitemap carrying books;
         * the index itself is `/sitemap.xml`).
         */
        val SITEMAP_SPECS: Map<String, SitemapSpec> = mapOf(
            "audiobookcoua" to SitemapSpec(
                sitemapUrls = listOf(
                    "https://audiobook.co.ua/post-sitemap.xml",
                    "https://audiobook.co.ua/post-sitemap2.xml",
                    "https://audiobook.co.ua/post-sitemap3.xml"
                )
            ) { path -> path.startsWith("https://audiobook.co.ua/") },
            "chytaylo" to SitemapSpec(
                sitemapUrls = listOf("https://chytaylo.com.ua/sitemap.xml")
            ) { path -> path.contains("/books/") },
            "sluhay" to SitemapSpec(
                sitemapUrls = listOf("https://sluhay.com/news_pages.xml")
            ) { path -> SLUHAY_BOOK_PATH_RE.containsMatchIn(path) },
            // #527 — audiobook-mp3.com publishes its Ukrainian inventory in
            // robots.txt (`sitemap_books-uk.xml`, measured 2026-09-12: 6 219
            // `/uk-audio-<id>-<slug>` URLs). The site's own `/sitemap.xml` is
            // an HTML 404 page, so only this child sitemap is read.
            "audiobookmp3" to SitemapSpec(
                sitemapUrls = listOf("https://audiobook-mp3.com/sitemap_books-uk.xml"),
                accept = { path -> path.startsWith("https://audiobook-mp3.com/uk-audio-") },
                // `/uk-audio-<id>-<author>-<title>`: the section marker and the
                // numeric id are not part of the Work identity, so matching runs
                // on the author-title tail only.
                slugOf = { url ->
                    url.substringAfterLast('/').replace(Regex("^uk-audio-\\d+-"), "")
                }
            )
        )

        /** `https://sluhay.com/<category>/<id>-<slug>.html` — the book inventory. */
        private val SLUHAY_BOOK_PATH_RE =
            Regex("""^https://sluhay\.com/[a-z0-9-]+/\d+-.+\.html$""")

        /** The pure-JVM default: no session, every sitemap stays cookie-free. */
        private val NO_COOKIES = object : SourceCookieProvider {
            override fun cookieFor(url: String): String = ""
        }
    }
}
