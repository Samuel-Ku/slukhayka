package com.slukhayka.audiobooks.data.catalog

import com.slukhayka.audiobooks.data.merge.MergeKey
import com.slukhayka.audiobooks.data.source.FakeSourceCookieProvider
import com.slukhayka.audiobooks.data.source.HttpFetcher
import com.slukhayka.audiobooks.data.source.SourceBook
import com.slukhayka.audiobooks.data.source.SourceRequestClass
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import okhttp3.ResponseBody.Companion.toResponseBody

/**
 * Spec-49 follow-up, layer B — the Work index refresher: sitemap URLs and
 * catalogue cards land in ONE index (cards carry the exact MergeKey), the
 * TTL bounds the network, and a persisted fresh index skips every request.
 * No network: the guarded transport is a canned fixture.
 */
class WorkIndexRefresherTest {

    private val coUaUrl = "https://audiobook.co.ua/post-sitemap.xml"
    private val chytayloUrl = "https://chytaylo.com.ua/sitemap.xml"
    private val sluhayUrl = "https://sluhay.com/news_pages.xml"

    private class FixtureFetcher(
        var docs: Map<String, String>,
        /** URLs that answer only with a Cookie header (a session-bound sitemap). */
        private val sessionRequired: Set<String> = emptySet(),
        /** #526 — the ETag each URL serves; a matching If-None-Match earns a 304. */
        val etags: MutableMap<String, String> = mutableMapOf(),
        val statuses: MutableMap<String, Int> = mutableMapOf()
    ) : HttpFetcher() {
        var calls = 0
        val headers = mutableMapOf<String, Map<String, String>>()
        val conditionalHeaders = mutableMapOf<String, Map<String, String>>()

        override fun getText(
            url: String,
            extraHeaders: Map<String, String>,
            requestClass: SourceRequestClass,
            cacheTtlMillis: Long
        ): String {
            calls++
            headers[url] = extraHeaders
            if (url in sessionRequired && extraHeaders["Cookie"].isNullOrBlank()) return ""
            return docs[url].orEmpty()
        }

        override fun getTextConditional(
            url: String,
            extraHeaders: Map<String, String>,
            etag: String?,
            lastModified: String?
        ): ConditionalText {
            calls++
            headers[url] = extraHeaders
            conditionalHeaders[url] = buildMap {
                etag?.let { put("If-None-Match", it) }
                lastModified?.let { put("If-Modified-Since", it) }
            }
            if (url in sessionRequired && extraHeaders["Cookie"].isNullOrBlank()) {
                return ConditionalText(0, "", etag, lastModified)
            }
            statuses[url]?.let { return ConditionalText(it, docs[url].orEmpty(), null, null) }
            val served = etags[url]
            if (served != null && etag == served) {
                return ConditionalText(304, "", served, lastModified)
            }
            return ConditionalText(200, docs[url].orEmpty(), served, lastModified)
        }
    }

    private fun sitemap(vararg locs: String): String =
        "<urlset>" + locs.joinToString("") { "<url><loc>$it</loc></url>" } + "</urlset>"

    private fun fetcher() = FixtureFetcher(
        mapOf(
            coUaUrl to sitemap("https://audiobook.co.ua/igra-dzheralda-stiven-king/"),
            chytayloUrl to sitemap("https://chytaylo.com.ua/books/tini-zabutykh-predkiv")
        )
    )

    private fun cardSources() = mapOf<String, WorkIndexRefresher.CardSource>(
        "knigionline" to WorkIndexRefresher.CardSource { _ ->
            listOf(
                SourceBook(
                    title = "Кобзар",
                    author = "Тарас Шевченко",
                    url = "https://knigi-online.com.ua/audioknyha-kobzar/",
                    sourceId = "knigionline"
                )
            )
        }
    )

    @Test
    fun `restarted multi carrier refresh rehydrates unchanged siblings beside a removed sitemap`() = runTest {
        val file = File.createTempFile("index-304-removal", ".tsv").apply { delete() }
        val validatorFile = File.createTempFile("index-304-validators", ".tsv").apply { delete() }
        try {
            var now = 1_000_000L
            val urls = WorkIndexRefresher.SITEMAP_SPECS.getValue("audiobookcoua").sitemapUrls
            fun book(name: String) = "https://audiobook.co.ua/$name/"
            val fetcher = FixtureFetcher(
                urls.mapIndexed { n, url -> url to sitemap(book("old-$n")) }.toMap(),
                etags = urls.associateWith { "v1" }.toMutableMap()
            )
            fun reader() = WorkIndexRefresher(fetcher, WorkIndexStore(file),
                validatorStore = SitemapValidatorStore(validatorFile), clock = { now })
            assertEquals(3, reader().refreshIfStale()!!.entriesFor("audiobookcoua").size)
            now += SitemapPolicy.SITEMAP_TTL_MS + 1
            fetcher.docs = fetcher.docs + (urls[0] to sitemap(book("new-first")))
            fetcher.etags[urls[0]] = "v2"
            fetcher.statuses[urls[2]] = 410
            val expected = setOf(book("new-first"), book("old-1"))
            assertEquals(expected, reader().refreshIfStale()!!.entriesFor("audiobookcoua").map { it.url }.toSet())
            assertEquals(12, fetcher.calls)
            assertNull("no validator without carrier inventory after restart", fetcher.conditionalHeaders[urls[1]]?.get("If-None-Match"))
            assertTrue(urls[2] !in SitemapValidatorStore(validatorFile).load())
            now += SitemapPolicy.SITEMAP_TTL_MS + 1
            assertEquals(expected, reader().refreshIfStale()!!.entriesFor("audiobookcoua").map { it.url }.toSet())
            assertEquals(18, fetcher.calls)
            assertEquals(expected, WorkIndexStore(file).load()!!.entries.map { it.url }.toSet())
        } finally { file.delete(); validatorFile.delete() }
    }

    @Test
    fun `gone catalog root clears public cards but a gone child page preserves them`() = runTest {
        for (code in listOf(404, 410)) {
            for (rootGone in listOf(true, false)) {
                val file = File.createTempFile("index-card-gone", ".tsv").apply { delete() }
                try {
                    val previous = CatalogIndexEntry("knigionline", "https://knigi-online.com.ua/retained/", "retained")
                    WorkIndexStore(file).save(PersistedWorkIndex(listOf(previous), 1_000_000L))
                    var attempts = 0
                    val transport = object : HttpFetcher() {
                        public override fun executeRequest(url: String, extraHeaders: Map<String, String>): okhttp3.Response {
                            attempts++
                            val root = url.endsWith("/post-sitemap.xml")
                            val status = if (root && !rootGone) 200 else code
                            val body = if (status == 200) sitemap("https://knigi-online.com.ua/audioknyha-missing/") else ""
                            return okhttp3.Response.Builder().request(okhttp3.Request.Builder().url(url).build())
                                .protocol(okhttp3.Protocol.HTTP_1_1).code(status).message("fixture")
                                .body(body.toResponseBody()).build()
                        }
                    }
                    val adapter = com.slukhayka.audiobooks.data.source.KnigiOnlineAdapter(transport)
                    val sitemapTransport = FixtureFetcher(emptyMap())
                    fun reader() = WorkIndexRefresher(sitemapTransport, WorkIndexStore(file),
                        cardSources = mapOf("knigionline" to WorkIndexRefresher.CardSource { adapter.fetchCatalog(it) }),
                        clock = { 1_000_000L + SitemapPolicy.SITEMAP_TTL_MS + 1 })
                    val entries = reader().refreshIfStale()!!.entriesFor("knigionline")
                    assertEquals("code=$code rootGone=$rootGone", if (rootGone) emptyList<CatalogIndexEntry>() else listOf(previous), entries)
                    assertEquals(if (rootGone) 1 else 2, attempts)
                    assertEquals(6, sitemapTransport.calls)
                    assertEquals(entries, reader().refreshIfStale()!!.entriesFor("knigionline"))
                    assertEquals(if (rootGone) 1 else 2, attempts)
                    assertEquals("valid empty restart does not crawl sitemaps", 6, sitemapTransport.calls)
                    assertEquals(entries, WorkIndexStore(file).load()!!.entries)
                } finally { file.delete() }
            }
        }
    }

    @Test
    fun `HTTP 503 from real card adapter preserves inventory without a thrown exception`() = runTest {
        val file = File.createTempFile("index-http-card", ".tsv").apply { delete() }
        try {
            var now = 1_000_000L
            val entry = CatalogIndexEntry("knigionline", "https://knigi-online.com.ua/retained/", "retained")
            WorkIndexStore(file).save(PersistedWorkIndex(listOf(entry), now))
            var status = 503
            var attempts = 0
            val transport = object : HttpFetcher() {
                public override fun executeRequest(url: String, extraHeaders: Map<String, String>): okhttp3.Response {
                    attempts++
                    return okhttp3.Response.Builder().request(okhttp3.Request.Builder().url(url).build())
                        .protocol(okhttp3.Protocol.HTTP_1_1).code(status).message("fixture")
                        .body((if (status == 200) "<urlset></urlset>" else "").toResponseBody()).build()
                }
            }
            val adapter = com.slukhayka.audiobooks.data.source.KnigiOnlineAdapter(transport)
            val sitemapTransport = FixtureFetcher(emptyMap())
            fun reader() = WorkIndexRefresher(sitemapTransport, WorkIndexStore(file),
                cardSources = mapOf("knigionline" to WorkIndexRefresher.CardSource { adapter.fetchCatalog(it) }),
                clock = { now })
            now += SitemapPolicy.SITEMAP_TTL_MS + 1
            assertEquals(listOf(entry), reader().refreshIfStale()!!.entriesFor("knigionline"))
            assertEquals(1, attempts)
            assertEquals(listOf(entry), reader().refreshIfStale()!!.entriesFor("knigionline"))
            assertEquals(1, attempts)
            now += SitemapPolicy.SITEMAP_TTL_MS + 1
            status = 200
            assertTrue(reader().refreshIfStale()!!.entriesFor("knigionline").isEmpty())
            assertEquals(2, attempts)
            assertEquals(12, sitemapTransport.calls)
        } finally { file.delete() }
    }

    @Test
    fun `thrown public card enumeration retains persisted inventory but successful empty clears it`() = runTest {
        val file = File.createTempFile("index-card-outage", ".tsv").apply { delete() }
        try {
            var now = 1_000_000L
            val entry = CatalogIndexEntry("knigionline", "https://knigi-online.com.ua/retained/", "retained")
            WorkIndexStore(file).save(PersistedWorkIndex(listOf(entry), now))
            val fetcher = FixtureFetcher(emptyMap())
            var failed = true
            val cards = mapOf("knigionline" to WorkIndexRefresher.CardSource {
                if (failed) error("temporary transport failure")
                emptyList()
            })
            fun reader() = WorkIndexRefresher(fetcher, WorkIndexStore(file), cardSources = cards, clock = { now })
            now += SitemapPolicy.SITEMAP_TTL_MS + 1
            assertEquals(listOf(entry), reader().refreshIfStale()!!.entriesFor("knigionline"))
            val calls = fetcher.calls
            assertEquals(listOf(entry), reader().refreshIfStale()!!.entriesFor("knigionline"))
            assertEquals(calls, fetcher.calls)
            now += SitemapPolicy.SITEMAP_TTL_MS + 1
            failed = false
            assertTrue(reader().refreshIfStale()!!.entriesFor("knigionline").isEmpty())
        } finally { file.delete() }
    }

    @Test
    fun `three sitemap carriers retain only failed carrier and never revive removed siblings`() = runTest {
        var now = 1_000_000L
        val urls = WorkIndexRefresher.SITEMAP_SPECS.getValue("audiobookcoua").sitemapUrls
        fun book(name: String) = "https://audiobook.co.ua/$name/"
        val fetcher = FixtureFetcher(urls.mapIndexed { n, url -> url to sitemap(book("old-$n")) }.toMap())
        val reader = WorkIndexRefresher(fetcher, clock = { now })
        assertEquals(3, reader.refreshIfStale()!!.entriesFor("audiobookcoua").size)
        assertEquals(6, fetcher.calls)
        now += SitemapPolicy.SITEMAP_TTL_MS + 1
        fetcher.docs = fetcher.docs + (urls[0] to sitemap(book("new-first")))
        fetcher.statuses[urls[1]] = 503
        fetcher.statuses[urls[2]] = 410
        assertEquals(setOf(book("new-first"), book("old-1")),
            reader.refreshIfStale()!!.entriesFor("audiobookcoua").map { it.url }.toSet())
        assertEquals(12, fetcher.calls)
        now += SitemapPolicy.SITEMAP_TTL_MS + 1
        fetcher.statuses[urls[0]] = 304
        fetcher.statuses.remove(urls[1])
        fetcher.docs = fetcher.docs + (urls[1] to sitemap(book("new-second")))
        fetcher.statuses[urls[2]] = 404
        assertEquals(setOf(book("new-first"), book("new-second")),
            reader.refreshIfStale()!!.entriesFor("audiobookcoua").map { it.url }.toSet())
        assertEquals(18, fetcher.calls)
    }

    @Test
    fun `legacy persisted multi carrier inventory is not restored across ambiguous removal`() = runTest {
        val file = File.createTempFile("index-carrier-legacy", ".tsv").apply { delete() }
        try {
            val urls = WorkIndexRefresher.SITEMAP_SPECS.getValue("audiobookcoua").sitemapUrls
            val old = CatalogIndexEntry("audiobookcoua", "https://audiobook.co.ua/removed/", "removed")
            WorkIndexStore(file).save(PersistedWorkIndex(listOf(old), 1_000_000L))
            val fresh = "https://audiobook.co.ua/new-book/"
            val fetcher = FixtureFetcher(mapOf(urls[0] to sitemap(fresh)), statuses = mutableMapOf(urls[1] to 503, urls[2] to 410))
            val reader = WorkIndexRefresher(fetcher, WorkIndexStore(file), clock = { 1_000_000L + SitemapPolicy.SITEMAP_TTL_MS + 1 })
            assertEquals(listOf(fresh), reader.refreshIfStale()!!.entriesFor("audiobookcoua").map { it.url })
            assertEquals(6, fetcher.calls)
            assertEquals(listOf(fresh), WorkIndexStore(file).load()!!.entries.map { it.url })
        } finally { file.delete() }
    }

    @Test
    fun `partial 503 preserves public inventory through restart without extra requests`() = runTest {
        val file = File.createTempFile("index-outage", ".tsv").apply { delete() }
        try {
            var now = 1_000_000L
            val fetcher = fetcher()
            fun reader() = WorkIndexRefresher(fetcher, WorkIndexStore(file), clock = { now })
            val initial = reader().refreshIfStale()!!
            assertEquals(6, fetcher.calls)
            val expected = initial.entriesFor("chytaylo").single()
            assertEquals(expected, reader().refreshIfStale()!!.entriesFor("chytaylo").single())
            assertEquals(6, fetcher.calls)
            now += SitemapPolicy.SITEMAP_TTL_MS + 1
            fetcher.statuses[chytayloUrl] = 503
            assertEquals(expected, reader().refreshIfStale()!!.entriesFor("chytaylo").single())
            assertEquals(12, fetcher.calls)
            assertEquals(expected, reader().refreshIfStale()!!.entriesFor("chytaylo").single())
            assertEquals(12, fetcher.calls)

            // A successful changed inventory replaces rather than unions old URLs.
            now += SitemapPolicy.SITEMAP_TTL_MS + 1
            fetcher.statuses.remove(chytayloUrl)
            fetcher.docs = fetcher.docs + (chytayloUrl to sitemap("https://chytaylo.com.ua/books/new-volume"))
            val replaced = reader().refreshIfStale()!!.entriesFor("chytaylo")
            assertEquals(listOf("https://chytaylo.com.ua/books/new-volume"), replaced.map { it.url })
            now += SitemapPolicy.SITEMAP_TTL_MS + 1
            fetcher.docs = fetcher.docs + (chytayloUrl to sitemap())
            assertTrue(reader().refreshIfStale()!!.entriesFor("chytaylo").isEmpty())
            assertTrue(reader().refreshIfStale()!!.entriesFor("chytaylo").isEmpty())
            now += SitemapPolicy.SITEMAP_TTL_MS + 1
            fetcher.docs = fetcher.docs + (chytayloUrl to sitemap("https://chytaylo.com.ua/books/new-volume"))
            assertEquals(1, reader().refreshIfStale()!!.entriesFor("chytaylo").size)
            now += SitemapPolicy.SITEMAP_TTL_MS + 1
            fetcher.statuses[chytayloUrl] = 410
            assertTrue(reader().refreshIfStale()!!.entriesFor("chytaylo").isEmpty())
        } finally {
            file.delete()
        }
    }

    @Test
    fun `session inventory is never resurrected from persisted inventory during outage`() = runTest {
        val file = File.createTempFile("index-session", ".tsv").apply { delete() }
        try {
            val now = 1_000_000L
            val privateEntry = CatalogIndexEntry(
                "sluhay", "https://sluhay.com/kazka/5853-private-book.html", "private-book"
            )
            WorkIndexStore(file).save(PersistedWorkIndex(listOf(privateEntry), now))
            val fetcher = fetcher()
            val fresh = WorkIndexRefresher(fetcher, WorkIndexStore(file), clock = { now }).refreshIfStale()!!
            assertTrue(fresh.entriesFor("sluhay").isEmpty())
            assertEquals(0, fetcher.calls)
            val failed = WorkIndexRefresher(
                fetcher, WorkIndexStore(file), clock = { now + SitemapPolicy.SITEMAP_TTL_MS + 1 }
            ).refreshIfStale()!!
            assertTrue(failed.entriesFor("sluhay").isEmpty())
            assertTrue(WorkIndexStore(file).load()!!.entries.none { it.sourceId == "sluhay" })
        } finally {
            file.delete()
        }
    }

    @Test
    fun `sitemaps and cards land in one index and lookup prefers the card mergeKey`() = runTest {
        val refresher = WorkIndexRefresher(
            fetcher = fetcher(),
            store = null,
            cardSources = cardSources(),
            clock = { 1_000_000L }
        )

        val built = refresher.refreshIfStale()

        assertTrue((built?.size ?: 0) >= 3)
        assertEquals("knigionline", refresher.lookup("Кобзар", "Тарас Шевченко")?.sourceId)
        assertEquals("chytaylo", refresher.lookup("Тіні забутих предків", "Михайло Коцюбинський")?.sourceId)
        assertEquals("audiobookcoua", refresher.lookup("Ігри Джеральда", "Стівен Кінг")?.sourceId)
    }

    @Test
    fun `a persisted fresh index skips every request`() = runTest {
        val file = File.createTempFile("work-index", ".tsv").also { it.delete() }
        try {
            WorkIndexStore(file).save(
                PersistedWorkIndex(
                    entries = listOf(
                        CatalogIndexEntry(
                            sourceId = "knigionline",
                            url = "https://knigi-online.com.ua/audioknyha-kobzar/",
                            slug = "",
                            mergeKey = MergeKey.keyFor("Кобзар", "Тарас Шевченко")
                        )
                    ),
                    refreshedAtMs = 1_000_000L
                )
            )
            val fetcher = fetcher()
            val refresher = WorkIndexRefresher(
                fetcher = fetcher,
                store = WorkIndexStore(file),
                cardSources = cardSources(),
                clock = { 1_000_000L + 60_000L }
            )

            refresher.refreshIfStale()

            assertEquals(0, fetcher.calls)
            assertEquals("knigionline", refresher.lookup("Кобзар", "Тарас Шевченко")?.sourceId)
        } finally {
            file.delete()
        }
    }

    @Test
    fun `a stale persisted index rebuilds from the network`() = runTest {
        val file = File.createTempFile("work-index", ".tsv").also { it.delete() }
        try {
            WorkIndexStore(file).save(
                PersistedWorkIndex(
                    entries = listOf(CatalogIndexEntry("knigionline", "https://old.example/x", "")),
                    refreshedAtMs = 1_000_000L
                )
            )
            val fetcher = fetcher()
            val refresher = WorkIndexRefresher(
                fetcher = fetcher,
                store = WorkIndexStore(file),
                cardSources = cardSources(),
                clock = { 1_000_000L + SitemapPolicy.SITEMAP_TTL_MS + 1 }
            )

            val built = refresher.refreshIfStale()

            assertTrue(fetcher.calls >= 2)
            assertEquals("audiobookcoua", built?.lookup("Ігри Джеральда", "Стівен Кінг")?.sourceId)
        } finally {
            file.delete()
        }
    }

    @Test
    fun `a session-bound sitemap carries the host cookie and lands only book urls`() = runTest {
        // #725 — sluhay.com's inventory sits behind Cloudflare: the carrier
        // reads the live WebView cookie through the shared provider, and only
        // the book URLs (never category/tag/static pages) land.
        val fetcher = FixtureFetcher(
            docs = mapOf(
                sluhayUrl to sitemap(
                    "https://sluhay.com/ukrayinska-literatura/5855-melamed-gennadyy-myy-superdydus.html",
                    "https://sluhay.com/fantastika/5854-london-dzhek-kynec-kazki.html",
                    "https://sluhay.com/kazka/",
                    "https://sluhay.com/top.html"
                )
            ),
            sessionRequired = setOf(sluhayUrl)
        )
        val refresher = WorkIndexRefresher(
            fetcher = fetcher,
            store = null,
            cookieProvider = FakeSourceCookieProvider(mapOf("sluhay.com" to "cf_clearance=abc")),
            clock = { 1_000_000L }
        )

        val built = refresher.refreshIfStale()

        assertEquals("cf_clearance=abc", fetcher.headers[sluhayUrl]?.get("Cookie"))
        assertEquals("only the two book urls", 2, built?.size)
    }

    @Test
    fun `without a session the session-bound sitemap contributes nothing`() = runTest {
        val fetcher = FixtureFetcher(
            docs = mapOf(
                sluhayUrl to sitemap("https://sluhay.com/kazka/5853-melamed-gennadyy-myy-superdydus.html")
            ),
            sessionRequired = setOf(sluhayUrl)
        )
        val refresher = WorkIndexRefresher(
            fetcher = fetcher,
            store = null,
            cookieProvider = FakeSourceCookieProvider(),
            clock = { 1_000_000L }
        )

        // Best-effort: a cookie-free request stays blank, nothing is built.
        assertNull(refresher.refreshIfStale())
        assertEquals(0, fetcher.headers[sluhayUrl]?.size ?: 0)
    }

    // --- #526 — the sitemap index as a cheap weekly URL inventory ----------

    @Test
    fun `the persisted sitemap index lives a week across restarts`() = runTest {
        val file = File.createTempFile("work-index", ".tsv").apply { delete() }
        var now = 1_000_000L
        val first = fetcher()
        WorkIndexRefresher(
            fetcher = first,
            store = WorkIndexStore(file),
            cardSources = emptyMap(),
            clock = { now }
        ).refreshIfStale()
        val firstCalls = first.calls
        assertTrue(firstCalls > 0)

        // A restart inside the week reads the file, not the network.
        now += SitemapPolicy.SITEMAP_TTL_MS - 1
        val second = fetcher()
        WorkIndexRefresher(
            fetcher = second,
            store = WorkIndexStore(file),
            cardSources = emptyMap(),
            clock = { now }
        ).refreshIfStale()
        assertEquals("inside the week no sitemap is requested", 0, second.calls)

        // Past the week it reads them again.
        now += 2
        val third = fetcher()
        WorkIndexRefresher(
            fetcher = third,
            store = WorkIndexStore(file),
            cardSources = emptyMap(),
            clock = { now }
        ).refreshIfStale()
        assertTrue("past the week the sitemaps are read again", third.calls > 0)
        file.delete()
    }

    @Test
    fun `explicit empty XML sitemap replaces prior inventory and restart does not fetch again`() = runTest {
        val file = File.createTempFile("index-explicit-empty", ".tsv").apply { delete() }
        try {
            var now = 1_000_000L
            val fetcher = fetcher()
            val reader = WorkIndexRefresher(fetcher, WorkIndexStore(file), clock = { now })
            assertEquals(2, reader.refreshIfStale()!!.size)
            now += SitemapPolicy.SITEMAP_TTL_MS + 1
            fetcher.docs = WorkIndexRefresher.SITEMAP_SPECS.values.flatMap { it.sitemapUrls }
                .associateWith { "<?xml version=\"1.0\"?>\n<?xml-stylesheet type=\"text/xsl\" href=\"/map.xsl\"?>\n<urlset xmlns=\"http://www.sitemaps.org/schemas/sitemap/0.9\"></urlset>" }
            assertEquals(0, reader.refreshIfStale()!!.size)
            assertEquals(12, fetcher.calls)
            assertEquals(emptyList<CatalogIndexEntry>(), WorkIndexStore(file).load()!!.entries)
            val restarted = WorkIndexRefresher(fetcher, WorkIndexStore(file), clock = { now })
            assertEquals(0, restarted.refreshIfStale()!!.size)
            assertEquals(12, fetcher.calls)
        } finally { file.delete() }
    }

    @Test
    fun `broken XML or any DTD preserves inventory without external requests`() = runTest {
        val file = File.createTempFile("index-reject-xml", ".tsv").apply { delete() }
        try {
            var now = 1_000_000L
            val fetcher = fetcher()
            val reader = WorkIndexRefresher(fetcher, WorkIndexStore(file), clock = { now })
            val expected = reader.refreshIfStale()!!.allEntriesSnapshot.toSet()
            val invalidDocuments = listOf(
                "<urlset><url><loc></urlset>",
                "<?xml version=\"1.0\"?><urlset><url><loc>https://chytaylo.com.ua/books/lost",
                "<!DOCTYPE urlset [<!ENTITY book \"https://chytaylo.com.ua/books/injected\">]><urlset></urlset>",
                "<!DOCTYPE urlset SYSTEM \"https://outside.example/catalog.dtd\"><urlset></urlset>"
            )
            for ((index, document) in invalidDocuments.withIndex()) {
                now += SitemapPolicy.SITEMAP_TTL_MS + 1
                fetcher.docs = mapOf(coUaUrl to document, chytayloUrl to document)
                assertEquals("payload=$document", expected, reader.refreshIfStale()!!.allEntriesSnapshot.toSet())
                assertEquals((index + 2) * 6, fetcher.calls)
                val restarted = WorkIndexRefresher(fetcher, WorkIndexStore(file), clock = { now })
                assertEquals(expected, restarted.refreshIfStale()!!.allEntriesSnapshot.toSet())
                assertEquals("restart never refetches rejected XML", (index + 2) * 6, fetcher.calls)
            }
        } finally { file.delete() }
    }

    @Test
    fun `self closing empty sitemap is authoritative and survives restart`() = runTest {
        val file = File.createTempFile("index-empty-xml", ".tsv").apply { delete() }
        try {
            var now = 1_000_000L
            val fetcher = fetcher()
            val reader = WorkIndexRefresher(fetcher, WorkIndexStore(file), clock = { now })
            assertEquals(2, reader.refreshIfStale()!!.size)
            now += SitemapPolicy.SITEMAP_TTL_MS + 1
            fetcher.docs = WorkIndexRefresher.SITEMAP_SPECS.values.flatMap { it.sitemapUrls }
                .associateWith { "<urlset/>" }
            assertEquals(0, reader.refreshIfStale()!!.size)
            assertEquals(0, WorkIndexRefresher(fetcher, WorkIndexStore(file), clock = { now }).refreshIfStale()!!.size)
            assertEquals(12, fetcher.calls)
        } finally { file.delete() }
    }

    @Test
    fun `a malformed sitemap never erases the last good index`() = runTest {
        val file = File.createTempFile("work-index", ".tsv").apply { delete() }
        var now = 1_000_000L
        val fetcher = fetcher()
        val refresher = WorkIndexRefresher(
            fetcher = fetcher,
            store = WorkIndexStore(file),
            cardSources = emptyMap(),
            clock = { now }
        )
        val built = refresher.refreshIfStale()
        assertTrue(built!!.size > 0)

        // Past the TTL the sources answer garbage — the previous index stays.
        now += SitemapPolicy.SITEMAP_TTL_MS + 1
        fetcher.docs = mapOf(
            coUaUrl to "<html>challenge</html>",
            chytayloUrl to "<html>challenge</html>"
        )
        val again = refresher.refreshIfStale()

        assertEquals("the last good index is still served", built.size, again!!.size)
        assertEquals(built.allEntriesSnapshot.toSet(), again.allEntriesSnapshot.toSet())
        assertEquals(built.allEntriesSnapshot.toSet(), WorkIndexStore(file).load()!!.entries.toSet())
        val afterChallenge = fetcher.calls
        val restarted = WorkIndexRefresher(fetcher, WorkIndexStore(file), clock = { now }).refreshIfStale()
        assertEquals(built.allEntriesSnapshot.toSet(), restarted!!.allEntriesSnapshot.toSet())
        assertEquals("restart reuses preserved inventory", afterChallenge, fetcher.calls)
        file.delete()
    }

    @Test
    fun `reading candidates makes no request and stays inside the bound`() = runTest {
        val fetcher = fetcher()
        val refresher = WorkIndexRefresher(
            fetcher = fetcher,
            store = null,
            cardSources = emptyMap(),
            clock = { 1_000_000L }
        )
        refresher.refreshIfStale()
        val afterRefresh = fetcher.calls

        val candidates = refresher.candidates("Ігри Джеральда", "Стівен Кінг")

        assertTrue(candidates.isNotEmpty())
        assertTrue("at most three candidate pages", candidates.size <= CatalogWorkIndex.MAX_CANDIDATES)
        assertEquals("the index answers locally — no hidden crawl", afterRefresh, fetcher.calls)
    }

    @Test
    fun `a conditional 304 extends the index without re-downloading it`() = runTest {
        val indexFile = File.createTempFile("work-index", ".tsv").apply { delete() }
        val validatorsFile = File.createTempFile("sitemap-validators", ".tsv").apply { delete() }
        var now = 1_000_000L
        val fetcher = FixtureFetcher(
            docs = mapOf(
                coUaUrl to sitemap("https://audiobook.co.ua/igra-dzheralda-stiven-king/"),
                chytayloUrl to sitemap("https://chytaylo.com.ua/books/tini-zabutykh-predkiv")
            ),
            etags = mutableMapOf(coUaUrl to "\"v1\"", chytayloUrl to "\"c1\"")
        )
        val refresher = WorkIndexRefresher(
            fetcher = fetcher,
            store = WorkIndexStore(indexFile),
            cardSources = emptyMap(),
            validatorStore = SitemapValidatorStore(validatorsFile),
            clock = { now }
        )
        val built = refresher.refreshIfStale()
        assertTrue(built!!.size > 0)
        assertTrue("the validator is persisted", validatorsFile.readText().contains("\"v1\""))

        // Past the week the sweep is CONDITIONAL and both carriers answer 304.
        now += SitemapPolicy.SITEMAP_TTL_MS + 1
        val callsBefore = fetcher.calls
        val again = refresher.refreshIfStale()
        assertEquals("the same index is served", built.size, again!!.size)
        assertEquals("\"v1\"", fetcher.conditionalHeaders[coUaUrl]?.get("If-None-Match"))

        // A 304 extended the window: the next read makes no request at all.
        val callsAfterSweep = fetcher.calls
        assertTrue(callsAfterSweep > callsBefore)
        refresher.refreshIfStale()
        assertEquals("a 304 renewed the week", callsAfterSweep, fetcher.calls)
        indexFile.delete()
        validatorsFile.delete()
    }

    @Test
    fun `a partial 304 keeps that carrier's stored entries`() = runTest {
        val indexFile = File.createTempFile("work-index", ".tsv").apply { delete() }
        val validatorsFile = File.createTempFile("sitemap-validators", ".tsv").apply { delete() }
        var now = 1_000_000L
        val fetcher = FixtureFetcher(
            docs = mapOf(
                coUaUrl to sitemap("https://audiobook.co.ua/igra-dzheralda-stiven-king/"),
                chytayloUrl to sitemap("https://chytaylo.com.ua/books/tini-zabutykh-predkiv")
            ),
            etags = mutableMapOf(coUaUrl to "\"v1\"", chytayloUrl to "\"c1\"")
        )
        val refresher = WorkIndexRefresher(
            fetcher = fetcher,
            store = WorkIndexStore(indexFile),
            cardSources = emptyMap(),
            validatorStore = SitemapValidatorStore(validatorsFile),
            clock = { now }
        )
        refresher.refreshIfStale()

        // co.ua is unchanged (304) while chytaylo publishes a new book.
        now += SitemapPolicy.SITEMAP_TTL_MS + 1
        fetcher.docs = fetcher.docs + (chytayloUrl to sitemap("https://chytaylo.com.ua/books/nova-knyga"))
        fetcher.etags[chytayloUrl] = "\"c2\""
        val again = refresher.refreshIfStale()

        assertNotNull("the 304 carrier's stored entries are reused", again!!.lookup("Ігри Джеральда", "Стівен Кінг"))
        assertEquals("chytaylo", again.entriesFor("chytaylo").single().sourceId)
        assertTrue(again.entriesFor("chytaylo").single().url.contains("nova-knyga"))
        indexFile.delete()
        validatorsFile.delete()
    }

    @Test
    fun `the audiobookmp3 uk sitemap lands its inventory`() = runTest {
        val mp3Url = "https://audiobook-mp3.com/sitemap_books-uk.xml"
        val fetcher = FixtureFetcher(
            docs = mapOf(
                mp3Url to sitemap(
                    "https://audiobook-mp3.com/uk-audio-6163-andrij-kokotjuha-klub-bojaguziv",
                    "https://audiobook-mp3.com/about-us"
                )
            )
        )
        val refresher = WorkIndexRefresher(
            fetcher = fetcher,
            store = null,
            cardSources = emptyMap(),
            clock = { 1_000_000L }
        )

        val built = refresher.refreshIfStale()

        assertEquals("only the book page is an entry", 1, built!!.entriesFor("audiobookmp3").size)
        assertEquals(
            "https://audiobook-mp3.com/uk-audio-6163-andrij-kokotjuha-klub-bojaguziv",
            built.entriesFor("audiobookmp3").single().url
        )
        assertTrue(
            "the Cyrillic query matches the transliterated slug locally",
            refresher.candidates("Клуб боягузів", "Андрій Кокотюха").isNotEmpty()
        )
    }
}
