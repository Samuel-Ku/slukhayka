package com.slukhayka.audiobooks.player

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Spec-32 T4 (#234) — the pure self-healing decision: only a 404/403/410 stream
 * failure heals (one background re-fetch + one retry with the fresh URL);
 * every other status or an exhausted heal budget surfaces the honest failure
 * immediately. The cause-chain walk ([StreamHealPolicy.responseCodeOf]) is
 * covered by the Robolectric player wiring tests, where a real
 * InvalidResponseCodeException can be built.
 */
class StreamHealPolicyTest {

    @Test
    fun `eligible HTTP failures get exactly one attempt`() {
        for (code in listOf(403, 404, 410)) {
            assertTrue("HTTP $code", StreamHealPolicy.shouldHeal(code, 0))
            assertFalse("HTTP $code after retry", StreamHealPolicy.shouldHeal(code, 1))
            assertFalse("HTTP $code past budget", StreamHealPolicy.shouldHeal(code, 2))
            assertTrue("HTTP $code", StreamHealPolicy.budgetExhausted(code, 1))
        }
    }

    @Test
    fun `other failures never trigger a retry`() {
        for (code in listOf(null, 200, 301, 302, 429, 500, 503)) {
            assertFalse("status $code", StreamHealPolicy.shouldHeal(code, 0))
        }
    }

    @Test
    fun `the exhaustion mirror fires exactly when the budget is spent`() {
        assertTrue(StreamHealPolicy.budgetExhausted(403, healAttempts = 2))
        assertFalse(StreamHealPolicy.budgetExhausted(404, healAttempts = 0))
        assertFalse("a server error is never a spent heal budget", StreamHealPolicy.budgetExhausted(500, healAttempts = 5))
        assertFalse(StreamHealPolicy.budgetExhausted(null, healAttempts = 5))
    }

    // ---------------------------------------------------------------------
    // #528 — a refused substituted body heals like a moved file, on the SAME
    // budget, but is never reported as a dead book.
    // ---------------------------------------------------------------------

    @Test
    fun `a refused substituted body heals on the shared budget`() {
        assertTrue(StreamHealPolicy.shouldHeal(null, healAttempts = 0, substituted = true))
        assertTrue(StreamHealPolicy.shouldHeal(200, healAttempts = 0, substituted = true))
        assertFalse(
            StreamHealPolicy.shouldHeal(
                null,
                healAttempts = StreamHealPolicy.MAX_HEAL_ATTEMPTS,
                substituted = true
            )
        )
    }

    @Test
    fun `a substitution is recognised through the cause chain`() {
        val refused = SubstitutedStreamException(1_701L, 52L, "https://example.org/ch1.mp3")
        assertTrue(StreamHealPolicy.isSubstituted(refused))
        assertTrue(StreamHealPolicy.isSubstituted(java.io.IOException("wrapped", refused)))
        assertFalse(StreamHealPolicy.isSubstituted(java.io.IOException("boom")))
        assertFalse(StreamHealPolicy.isSubstituted(null))
    }

    @Test
    fun `a substituted stream is never called an unavailable book`() {
        // The source answered — it answered wrong. «Книга недоступна» would be
        // a claim we cannot support, so it keeps the generic honest failure.
        assertFalse(
            StreamHealPolicy.budgetExhausted(200, healAttempts = StreamHealPolicy.MAX_HEAL_ATTEMPTS)
        )
    }
}
