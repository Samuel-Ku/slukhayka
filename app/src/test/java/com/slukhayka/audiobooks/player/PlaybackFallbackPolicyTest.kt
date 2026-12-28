package com.slukhayka.audiobooks.player

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * #504 — the pure playback-fallback decision: a proven remote 403/404 may
 * swap the chapter to a direct source once per prepare; everything else —
 * and any second attempt — stays on the honest path (the #479 answer: the
 * fallback can never mask a local bug because local failures never qualify).
 */
class PlaybackFallbackPolicyTest {

    @Test
    fun `a blocked notice attempts one fallback without an HTTP error code`() {
        assertTrue(PlaybackFallbackPolicy.shouldAttempt(null, 0, blockedNotice = true))
        assertFalse(PlaybackFallbackPolicy.shouldAttempt(null, 1, blockedNotice = true))
    }

    @Test
    fun `eligible HTTP failures get exactly one attempt`() {
        for (code in listOf(403, 404)) {
            assertTrue("HTTP $code", PlaybackFallbackPolicy.shouldAttempt(code, 0))
            assertFalse("HTTP $code after retry", PlaybackFallbackPolicy.shouldAttempt(code, 1))
            assertFalse("HTTP $code past budget", PlaybackFallbackPolicy.shouldAttempt(code, 2))
        }
    }

    @Test
    fun `other failures never trigger a retry`() {
        for (code in listOf(null, 301, 429, 500, 503)) {
            assertFalse("status $code", PlaybackFallbackPolicy.shouldAttempt(code, 0))
        }
    }

    @Test
    fun `cross Edition boundaries require positive equal durations not equal counts or totals`() {
        assertTrue(PlaybackFallbackPolicy.sameChapterBoundaries(listOf(2400L, 1200L), listOf(2400L, 1200L)))
        assertFalse(PlaybackFallbackPolicy.sameChapterBoundaries(listOf(2400L, 1200L), listOf(2100L, 1500L)))
        assertFalse(PlaybackFallbackPolicy.sameChapterBoundaries(listOf(2400L, 1200L), listOf(1200L, 1200L, 1200L)))
        assertFalse(PlaybackFallbackPolicy.sameChapterBoundaries(listOf(0L, 1200L), listOf(0L, 1200L)))
        assertFalse(PlaybackFallbackPolicy.sameChapterBoundaries(emptyList(), emptyList()))
    }
}
