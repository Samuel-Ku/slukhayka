package com.slukhayka.audiobooks.player

import com.slukhayka.audiobooks.data.catalog.CatalogAvailabilityPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * #471 (spec #462, Implementation Decision 8) — the pure «розумний retry»
 * decision: (a) локальний файл розділу існує → грати з нього; (b) інакше
 * один обмежений ре-резолв джерел; (c) нічого не знайдено → чесне
 * «Книга недоступна» + явні браузерні двері для ЛЮБОГО BROWSER джерела.
 */
class SmartRetryPolicyTest {

    @get:Rule
    val tmp = TemporaryFolder()

    // --- (a) локальний файл перемагає -------------------------------------

    @Test
    fun `a real downloaded file is a ready local copy`() {
        val file = tmp.newFile("chapter01.mp3")
        file.writeBytes(ByteArray(512))
        assertTrue(SmartRetryPolicy.localFileReady(file.absolutePath))
    }

    // --- (a.1) ADR-0061: a SAF document URI is a local address too ---------

    @Test
    fun `a document uri counts as a local address without any copy`() {
        assertTrue(SmartRetryPolicy.isLocalDocumentAddress("content://tree/books/01.mp3"))
        assertFalse(SmartRetryPolicy.isLocalDocumentAddress("https://example.com/01.mp3"))
        assertFalse(SmartRetryPolicy.isLocalDocumentAddress(null))
        assertFalse(SmartRetryPolicy.isLocalDocumentAddress(""))
    }

    @Test
    fun `a track is local when its file exists or its address is a document`() {
        val file = tmp.newFile("ready.mp3")
        file.writeBytes(ByteArray(512))

        assertTrue(SmartRetryPolicy.localAddressReady(file.absolutePath, "content://tree/books/01.mp3"))
        assertTrue(SmartRetryPolicy.localAddressReady(null, "content://tree/books/01.mp3"))
        assertFalse(SmartRetryPolicy.localAddressReady(null, "https://example.com/01.mp3"))
        assertFalse(SmartRetryPolicy.localAddressReady("/nonexistent/missing.mp3", "https://example.com/01.mp3"))
    }

    @Test
    fun `a dead local document is not a ready local address`() {
        assertFalse(
            SmartRetryPolicy.localAddressReady(
                localFilePath = null,
                url = "content://revoked/01.mp3"
            ) { false }
        )
        assertTrue(
            SmartRetryPolicy.localAddressReady(
                localFilePath = null,
                url = "content://tree/books/01.mp3"
            ) { true }
        )
        val file = tmp.newFile("ready2.mp3")
        file.writeBytes(ByteArray(512))
        assertTrue(
            SmartRetryPolicy.localAddressReady(
                localFilePath = file.absolutePath,
                url = "https://example.com/01.mp3"
            ) { false }
        )
    }

    @Test
    fun `a dead local document offers access recovery before any re-resolve`() {
        assertEquals(
            SmartRetryPolicy.Decision.LocalAccessRecovery,
            SmartRetryPolicy.decide(
                localAddressReady = false,
                canReResolve = true,
                localDocumentUnreadable = true
            )
        )
        assertEquals(
            SmartRetryPolicy.Decision.LocalAccessRecovery,
            SmartRetryPolicy.decide(
                localAddressReady = false,
                canReResolve = false,
                localDocumentUnreadable = true
            )
        )
        assertEquals(
            SmartRetryPolicy.Decision.ReResolve,
            SmartRetryPolicy.decide(
                localAddressReady = false,
                canReResolve = true,
                localDocumentUnreadable = false
            )
        )
    }

    @Test
    fun `a missing or empty local path never counts as local`() {
        assertFalse(SmartRetryPolicy.localFileReady(null))
        assertFalse(SmartRetryPolicy.localFileReady(""))
        assertFalse(SmartRetryPolicy.localFileReady("/nonexistent/missing.mp3"))
        // The buildMediaItem threshold: a stub file is not a local copy.
        val stub = tmp.newFile("stub.mp3")
        stub.writeBytes(ByteArray(50))
        assertFalse(SmartRetryPolicy.localFileReady(stub.absolutePath))
    }

    @Test
    fun `регресія — скачана книга грає після смерті remote`() {
        // The local file wins UNCONDITIONALLY: even with the re-resolve memo
        // exhausted, the retry plays the downloaded copy instead of knocking
        // on the dead remote.
        assertEquals(
            SmartRetryPolicy.Decision.PlayLocal,
            SmartRetryPolicy.decide(localAddressReady = true, canReResolve = true)
        )
        assertEquals(
            SmartRetryPolicy.Decision.PlayLocal,
            SmartRetryPolicy.decide(localAddressReady = true, canReResolve = false)
        )
    }

    // --- (b) ре-резолв на retry -------------------------------------------

    @Test
    fun `without a local copy a fresh memo allows one re-resolve`() {
        assertEquals(
            SmartRetryPolicy.Decision.ReResolve,
            SmartRetryPolicy.decide(localAddressReady = false, canReResolve = true)
        )
    }

    // --- (c) чесна відмова -------------------------------------------------

    @Test
    fun `an exhausted memo surfaces the honest unavailability`() {
        assertEquals(
            SmartRetryPolicy.Decision.Unavailable,
            SmartRetryPolicy.decide(localAddressReady = false, canReResolve = false)
        )
    }

    // --- явні браузерні двері ---------------------------------------------

    @Test
    fun `only BROWSER sources get a door`() {
        val doors = SmartRetryPolicy.browserDoorSourceIds(
            listOf("4read", "soundbooks", "sluhayua", "audiobookmp3", "lihtar", "sluhay", "sluhayknigi", "local")
        )
        // 4read is a SCAM source: the door mechanism stays for the Cloudflare
        // services, but never for it (listener decision 2026-09-13, ADR-0037).
        assertEquals(listOf("sluhay", "sluhayknigi"), doors)
    }

    @Test
    fun `doors are distinct and drop blank ids`() {
        val doors = SmartRetryPolicy.browserDoorSourceIds(listOf("sluhay", "sluhay", "", "sluhayknigi"))
        assertEquals(listOf("sluhay", "sluhayknigi"), doors)
    }

    @Test
    fun `a scam source never gets a browser door even among others`() {
        assertTrue(
            "4read's browser session serves a 52-second scam ad, not the book",
            SmartRetryPolicy.browserDoorSourceIds(listOf("soundbooks", "4read", "lihtar", "sluhay"))
                .none { it == "4read" }
        )
    }

    @Test
    fun `a direct-only book has no browser door`() {
        assertTrue(
            SmartRetryPolicy.browserDoorSourceIds(listOf("soundbooks", "sluhayua", "lihtar")).isEmpty()
        )
    }

    // --- #519: альтернативне джерело після невдалого відновлення ----------

    @Test
    fun `a verified same-narration candidate is confirmed automatically`() {
        // The book's own narrator is a known claim and the candidate agrees —
        // the same rendition: continue without a confirmation round-trip.
        assertTrue(
            SmartRetryPolicy.isSameNarration(
                storedNarrator = "Валерій Завалко",
                candidateNarrator = "валерій завалко"
            )
        )
    }

    @Test
    fun `a blank stored narrator makes the candidate unknown - confirmation required`() {
        // An unknown own narration is never automatically the same one; the
        // listener confirms (AC: «Невідома або інша начитка не вважається
        // автоматично тією самою»).
        assertFalse(
            SmartRetryPolicy.isSameNarration(
                storedNarrator = "",
                candidateNarrator = "Інший читець"
            )
        )
        assertFalse(SmartRetryPolicy.isSameNarration(storedNarrator = "", candidateNarrator = ""))
    }

    @Test
    fun `a placeholder narrator claim is an absent claim - confirmation required`() {
        // The «4read…» placeholder is scrubbed to absent everywhere else; the
        // same-narration verdict must not treat it as evidence of a voice.
        assertFalse(
            SmartRetryPolicy.isSameNarration(
                storedNarrator = "4read narrator",
                candidateNarrator = "4read narrator"
            )
        )
    }

    @Test
    fun `a different narrator is a different narration`() {
        assertFalse(
            SmartRetryPolicy.isSameNarration(
                storedNarrator = "Валерій Завалко",
                candidateNarrator = "Інший читець"
            )
        )
    }

    @Test
    fun `alternative candidates exclude the sources the book already has`() {
        val candidates = SmartRetryPolicy.alternativeSourceCandidates(
            bookSourceIds = listOf("4read", "soundbooks", "local"),
            resultSourceIds = listOf("4read", "sluhayua", "soundbooks", "audiobookmp3"),
            urlOf = { sourceId -> "https://$sourceId.example/book" }
        )
        // The book's own sources never become alternatives; remaining DIRECT
        // candidates ride the shared capability order (sluhayua → audiobookmp3).
        assertEquals(listOf("sluhayua", "audiobookmp3"), candidates)
    }

    @Test
    fun `alternative candidates need a resolvable url`() {
        val candidates = SmartRetryPolicy.alternativeSourceCandidates(
            bookSourceIds = listOf("4read"),
            resultSourceIds = listOf("soundbooks", "lihtar"),
            urlOf = { sourceId -> if (sourceId == "lihtar") "" else "https://" + sourceId + ".example/book" }
        )
        assertEquals(listOf("soundbooks"), candidates)
    }

    @Test
    fun `unknown-mode sources are never automatic candidates`() {
        // An UNKNOWN source (not in the direct set) is never offered as an
        // automatic candidate — the import door would guess its shape.
        val candidates = SmartRetryPolicy.alternativeSourceCandidates(
            bookSourceIds = listOf("soundbooks"),
            resultSourceIds = listOf("mystery-source"),
            urlOf = { "https://mystery.example/book" }
        )
        assertTrue(candidates.isEmpty())
    }

    @Test
    fun `a full result still names candidates - the verdict stays manual`() {
        // The candidate LIST is only a hint for the listener: nothing imports
        // or switches until the explicit confirmation (no silent chains).
        val candidates = SmartRetryPolicy.alternativeSourceCandidates(
            bookSourceIds = listOf("4read"),
            resultSourceIds = listOf("soundbooks"),
            urlOf = { "https://sound-books.net/book.html" }
        )
        assertEquals(listOf("soundbooks"), candidates)
    }

    // --- SmartRetryMemo: обмежена послідовність спроб (ADR-0019) ----------

    @Test
    fun `a failed re-resolve blocks the automatic retry for the negative window`() {
        var now = 1_000_000L
        val memo = SmartRetryMemo(clock = { now })
        assertTrue(memo.canAttempt("book-1"))
        memo.recordFailure("book-1")
        // Immediately after the failure: bounded, no loop.
        assertFalse(memo.canAttempt("book-1"))
        now += CatalogAvailabilityPolicy.POSITIVE_TTL_MS // well past 15 min
        assertTrue(memo.canAttempt("book-1"))
    }

    @Test
    fun `a succeeded re-resolve is not repeated while fresh`() {
        var now = 1_000_000L
        val memo = SmartRetryMemo(clock = { now })
        memo.recordSuccess("book-1")
        assertFalse("just succeeded — the tracks are fresh", memo.canAttempt("book-1"))
        now += CatalogAvailabilityPolicy.POSITIVE_TTL_MS
        assertTrue("the positive verdict is stale at the exact boundary", memo.canAttempt("book-1"))
    }

    @Test
    fun `the negative window expires at the exact boundary`() {
        var now = 1_000_000L
        val memo = SmartRetryMemo(clock = { now })
        memo.recordFailure("book-1")
        now += CatalogAvailabilityPolicy.NEGATIVE_TTL_MS
        assertTrue("stale at the exact expiry boundary", memo.canAttempt("book-1"))
    }

    @Test
    fun `keys are independent`() {
        val memo = SmartRetryMemo()
        memo.recordFailure("book-1")
        assertTrue(memo.canAttempt("book-2"))
    }
}
