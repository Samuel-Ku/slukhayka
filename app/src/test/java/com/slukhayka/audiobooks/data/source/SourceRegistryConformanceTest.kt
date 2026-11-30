package com.slukhayka.audiobooks.data.source

import com.slukhayka.audiobooks.data.collections.MiniJson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.LocalDate

/**
 * ADR-0038 — the Android side of the parity gate: [SourceRegistry] must
 * mirror `sources.json` (repo root) fact for fact. The file is decoded with
 * the pure-JVM [MiniJson] (no Android, no network) and compared by FULL
 * equality — an added, removed or changed fact on either side fails the
 * build. The file is located by walking up from the test working directory
 * (Gradle runs :app tests with cwd = `app/`).
 *
 * The live 4read search door is additionally pinned to the registry's
 * template, so the door function and the carrier cannot drift.
 */
class SourceRegistryConformanceTest {

    private val decoded: List<SourceFacts> by lazy {
        val root = MiniJson.parse(locateSourcesJson().readText()) as? Map<*, *>
            ?: error("sources.json must be a JSON object")
        val rawEntries = root["sources"] as? List<*> ?: error("sources.json must carry a \"sources\" array")
        rawEntries.map { entry ->
            entry as? Map<*, *> ?: error("each source entry must be an object")
            @Suppress("UNCHECKED_CAST")
            decodeFacts(entry as Map<String, Any?>)
        }
    }

    private fun locateSourcesJson(): File {
        val start = File(System.getProperty("user.dir"))
        return generateSequence(start) { it.parentFile }
            .take(4)
            .map { File(it, "sources.json") }
            .firstOrNull { it.isFile }
            ?: error("sources.json not found above ${start.absolutePath}")
    }

    @Test
    fun `SourceRegistry mirrors sources json exactly`() {
        assertEquals(decoded.sortedBy { it.id }, SourceRegistry.entries.sortedBy { it.id })
    }

    @Test
    fun `json ids are unique and match the registry id set`() {
        val ids = decoded.map { it.id }
        assertEquals(ids.size, ids.toSet().size)
        assertEquals(ids.toSet(), SourceRegistry.ids())
    }

    @Test
    fun `registry order follows the json order`() {
        assertEquals(decoded.sortedBy { it.order }.map { it.id }, SourceRegistry.orderedSourceIds())
    }

    // --- #1175 — the appearance date: empty stays empty ---

    /**
     * The fifteen sources that predate the appearance-date decision, by name.
     * The pin is deliberately two-sided: dating one of them fails here, while
     * a NEW source (added with a real date after the decision) does not have
     * to touch this set — its own row in the carrier is the fact.
     */
    private val sourcesBeforeTheDecision = setOf(
        "4read", "soundbooks", "sluhayua", "sluhay", "audiobookmp3", "lihtar",
        "librivox", "audiobookcoua", "chytaylo", "ukrainianaudiobooks",
        "telegram", "sluhayknigi", "knigionline", "chitaka", "local"
    )

    @Test
    fun `no source that predates the decision is given an invented date`() {
        assertEquals(15, sourcesBeforeTheDecision.size)
        val rawById = ((MiniJson.parse(locateSourcesJson().readText()) as Map<*, *>)["sources"] as List<*>)
            .associateBy { (it as Map<*, *>)["id"] }
        for (id in sourcesBeforeTheDecision) {
            val raw = rawById[id] as? Map<*, *> ?: error("sources.json lost the row of $id")
            // #1175 + ADR-0014: nobody wrote these dates down. Today's date
            // would claim an appearance that never happened, so the carrier
            // declares the slot empty and the code must agree.
            assertEquals("$id: the carrier must keep the date empty", "", raw["appearedOn"])
            assertNull(
                "$id: the mirror must not carry an invented date",
                requireNotNull(SourceRegistry.facts(id)).appearedOn
            )
            assertNull("$id: the reader must not invent a date", SourceRegistry.appearedOn(id))
        }
    }

    @Test
    fun `a source added with a date hands back exactly that date`() {
        // A row in the carrier's own shape. The id is synthetic on purpose:
        // no registered source is dated yet, so the point is that a declared
        // date survives the carrier into the reader unchanged.
        val declared = mapOf(
            "id" to "new-source",
            "displayName" to "Нове джерело",
            "accessMode" to "DIRECT",
            "order" to 20,
            "appearedOn" to "2026-10-07"
        )
        assertEquals(LocalDate.of(2026, 10, 7), decodeFacts(declared).appearedOn)
        // ...and a row without the date stays unknown, never "today".
        assertNull(decodeFacts(declared - "appearedOn").appearedOn)
        assertNull("an unregistered source carries no date", SourceRegistry.appearedOn("new-source"))
    }

    @Test
    fun `a non-string appearance date fails the gate instead of reading as unknown`() {
        // The carrier is the gate's input, so the row goes through MiniJson
        // exactly as sources.json does (it hands JSON numbers over as
        // Double). A broken type must stop the build loudly instead of
        // masquerading as "nobody recorded the date".
        @Suppress("UNCHECKED_CAST")
        val row = MiniJson.parse(
            """{"id":"new-source","displayName":"Нове джерело","accessMode":"DIRECT","order":20,"appearedOn":20261007}"""
        ) as Map<String, Any?>
        val failure = assertThrows(IllegalStateException::class.java) { decodeFacts(row) }
        assertTrue(
            "the failure must name the key, was: ${failure.message}",
            failure.message.orEmpty().contains("appearedOn")
        )
    }

    @Test
    fun `4read is the one scam source - the carrier and the registry agree`() {
        assertEquals(setOf("4read"), decoded.filter { it.scam }.map { it.id }.toSet())
        assertEquals(setOf("4read"), SourceRegistry.scamIds())
        assertTrue(SourceRegistry.isScam("4read"))
        assertFalse(SourceRegistry.isScam("soundbooks"))
    }

    @Test
    fun `live fourread search door pins the registry template`() {
        val template = requireNotNull(SourceRegistry.searchDoorTemplate("4read"))
        val query = "Кобзар  Т. Шевченко"
        assertEquals(
            fourReadSearchUrl(query),
            template.replace("{q}", java.net.URLEncoder.encode(query.trim(), "UTF-8"))
        )
    }

    @Test
    fun `referer rules apply within their host scope only`() {
        // Scoped to the source's own audio hosts (exact or subdomain).
        assertEquals(
            mapOf("Referer" to "https://4read.org/"),
            SourceRegistry.refererHeaderFor("4read", "https://s1.reasd.org/audio.mp3")
        )
        // Never onto a foreign host (SEC-004).
        assertEquals(
            emptyMap<String, String>(),
            SourceRegistry.refererHeaderFor("4read", "https://archive.org/details/x")
        )
        assertEquals(
            mapOf("Referer" to "https://sound-books.net/"),
            SourceRegistry.refererHeaderFor("soundbooks", "https://arch.sound-books.net/x.mp3")
        )
        assertEquals(
            emptyMap<String, String>(),
            SourceRegistry.refererHeaderFor("soundbooks", "https://sound-books.net/page")
        )
        // Unscoped rules apply to any stream host.
        assertEquals(
            mapOf("Referer" to "https://sluhay.com/"),
            SourceRegistry.refererHeaderFor("sluhay", "https://cdn.redirectto.cc/x.mp3")
        )
        // #527 — audiobookmp3's referer reaches the site and its media CDN
        // (`*.redirectto.cc`) and nothing else.
        assertEquals(
            mapOf("Referer" to "https://audiobook-mp3.com/uk"),
            SourceRegistry.refererHeaderFor(
                "audiobookmp3",
                "https://9giiu0g54k8c.redirectto.cc/s05/2/6/7/2/0/track-0.mp3"
            )
        )
        assertEquals(
            mapOf("Referer" to "https://audiobook-mp3.com/uk"),
            SourceRegistry.refererHeaderFor("audiobookmp3", "https://audiobook-mp3.com/uk-audio-6163-x")
        )
        assertEquals(
            emptyMap<String, String>(),
            SourceRegistry.refererHeaderFor("audiobookmp3", "https://evil.example/track-0.mp3")
        )
        // Sources without a rule never carry a Referer.
        assertEquals(
            emptyMap<String, String>(),
            SourceRegistry.refererHeaderFor("lihtar", "https://lihtar.in.ua/x.mp3")
        )
    }

    // --- strict decoder (test-local; the registry mirror is the production reader) ---

    private fun decodeFacts(raw: Map<String, Any?>): SourceFacts = SourceFacts(
        id = raw.requireString("id"),
        displayName = raw.requireString("displayName"),
        homeUrl = raw.string("homeUrl"),
        contentLanguage = raw.string("contentLanguage"),
        // #1175 — the carrier's empty string (and an absent key) mean
        // "nobody recorded the date"; anything else must be a real ISO date,
        // and a non-string type is a broken carrier that must fail the gate
        // rather than quietly read as "unknown".
        appearedOn = when (val declared = raw["appearedOn"]) {
            null -> null
            is String -> declared.takeIf(String::isNotBlank)?.let(LocalDate::parse)
            else -> error("sources.json: \"appearedOn\" must be a string")
        },
        accessMode = SourceAccessMode.valueOf(raw.requireString("accessMode")),
        order = raw.int("order"),
        streamOnly = raw.bool("streamOnly"),
        liveDownloadPermission = raw.bool("liveDownloadPermission"),
        scam = raw.bool("scam"),
        referer = raw.map("referer")?.let {
            RefererRule(value = it.requireString("value"), scopeHosts = it.stringSet("scopeHosts"))
        },
        // Nullable fields decode absent → null (never ""), exactly like the registry.
        searchUrl = raw.string("searchUrl").takeIf(String::isNotBlank),
        searchHeaders = raw.map("searchHeaders")
            ?.mapValues { (_, value) -> value as? String ?: "" }
            ?: emptyMap(),
        catalogUrl = raw.string("catalogUrl").takeIf(String::isNotBlank),
        transportHosts = raw.stringSet("transportHosts"),
        browserProfile = raw.map("browserProfile")?.let {
            BrowserProfileFacts(
                pageHosts = it.stringSet("pageHosts"),
                audioHosts = it.stringSet("audioHosts"),
                homeUrl = it.string("homeUrl").takeIf(String::isNotBlank),
                // #1774 — the carrier declares the notice's identity, not prose.
                entryNotice = it.string("entryNotice")
                    .takeIf(String::isNotBlank)
                    ?.let(EntryNotice::valueOf),
                manifestProbe = it.bool("manifestProbe"),
                manifestPlaceholder = it.string("manifestPlaceholder").takeIf(String::isNotBlank),
                manifestPlaceholderReplacement = it.string("manifestPlaceholderReplacement").takeIf(String::isNotBlank),
                searchDoor = it.string("searchDoor").takeIf(String::isNotBlank),
                releaseBrowserDoor = it.bool("releaseBrowserDoor")
            )
        },
        telegramProfile = raw.map("telegramProfile")?.let {
            TelegramProfileFacts(
                groupUrl = it.string("groupUrl"),
                chatId = (it["chatId"] as? Number)?.toLong() ?: 0L,
                threadId = (it["threadId"] as? Number)?.toLong(),
                isForum = it.bool("isForum")
            )
        }
    )

    private fun Map<String, Any?>.requireString(key: String): String =
        this[key] as? String ?: error("sources.json: \"$key\" must be a string")

    private fun Map<String, Any?>.string(key: String): String = (this[key] as? String).orEmpty()

    private fun Map<String, Any?>.int(key: String): Int =
        (this[key] as? Number)?.toInt() ?: error("sources.json: \"$key\" must be a number")

    /**
     * Absent optional booleans decode to the data-class default (false) — a
     * source that does not declare the fact is not an error. A WRONG type
     * still fails: the registry mirror declares every fact with its real
     * value, so the full-equality assertion catches any mismatch.
     */
    private fun Map<String, Any?>.bool(key: String): Boolean =
        this[key] as? Boolean ?: false

    private fun Map<String, Any?>.map(key: String): Map<String, Any?>? =
        this[key] as? Map<String, Any?>

    private fun Map<String, Any?>.stringSet(key: String): Set<String> =
        ((this[key] as? List<*>) ?: emptyList<Any?>())
            .mapNotNull { it as? String }
            .toSet()
    @Test
    fun `the registered community group carries its real Telegram facts`() {
        val telegram = requireNotNull(SourceRegistry.facts("telegram"))
        assertEquals(SourceAccessMode.TELEGRAM, telegram.accessMode)
        assertEquals("https://t.me/slukhayka", telegram.homeUrl)

        val profile = requireNotNull(telegram.telegramProfile)
        assertEquals("https://t.me/slukhayka", profile.groupUrl)
        assertEquals(-1004476157917L, profile.chatId)
        assertEquals(573L, profile.threadId)
        assertTrue("the shared library lives in a forum topic", profile.isForum)
        assertTrue(
            "a TELEGRAM source carries no HTTP transport: audio is MTProto-only",
            telegram.transportHosts.isEmpty()
        )
    }
}
