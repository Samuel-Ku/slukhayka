package com.slukhayka.audiobooks.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * #1185 T6 / ADR-0043 §5 — the receiver only ever plays proxy URLs over HTTP,
 * so a book with any local address refuses the cast takeover with an
 * explanation instead of starting a session that cannot play.
 *
 * #1751 — a YouTube watch URL is HTTP and is not refused: the proxy resolves
 * it to a playable audio URL instead.
 */
class CastAvailabilityTest {

    @Test
    fun `a streamed book is castable`() {
        assertNull(
            CastAvailability.refusal(
                listOf(
                    "https://lihtar.in.ua/audio/0.mp3",
                    "http://example.org/audio/1.mp3"
                )
            )
        )
    }

    @Test
    fun `a local book is refused with an explanation`() {
        assertEquals(
            CastAvailability.LOCAL_BOOK_EXPLANATION,
            CastAvailability.refusal(listOf("content://tree/books/0.mp3"))
        )
        assertEquals(
            CastAvailability.LOCAL_BOOK_EXPLANATION,
            CastAvailability.refusal(listOf("file:///data/user/0/copies/0.mp3"))
        )
    }

    @Test
    fun `a mixed book is refused whole instead of silently skipping local chapters`() {
        assertEquals(
            CastAvailability.LOCAL_BOOK_EXPLANATION,
            CastAvailability.refusal(
                listOf(
                    "https://lihtar.in.ua/audio/0.mp3",
                    "content://tree/books/1.mp3"
                )
            )
        )
    }

    @Test
    fun `a youtube watch url is not refused - the proxy resolves it`() {
        assertNull(
            CastAvailability.refusal(
                listOf("https://www.youtube.com/watch?v=ozaZXk5Qcwc")
            )
        )
    }

    @Test
    fun `a missing stream anywhere refuses the entire queue without shifting indices`() {
        val url = "https://example.org/a.mp3"
        for (urls in listOf(emptyList(), listOf(null, url), listOf(url, null, url), listOf(url, " "))) {
            assertEquals(CastPlaybackController.NO_STREAM_EXPLANATION, CastAvailability.refusal(urls))
        }
    }

    @Test
    fun `a local book's disabled affordance explains that it plays from the phone`() {
        assertEquals(
            CastAvailability.LOCAL_BOOK_EXPLANATION,
            CastAvailability.unavailableExplanation("content://tree/books/0.mp3")
        )
        assertEquals(
            CastAvailability.LOCAL_BOOK_EXPLANATION,
            CastAvailability.unavailableExplanation("file:///data/user/0/copies/0.mp3")
        )
    }

    @Test
    fun `a book with no address keeps the no-stream explanation`() {
        assertEquals(
            CastPlaybackController.NO_STREAM_EXPLANATION,
            CastAvailability.unavailableExplanation("")
        )
        assertEquals(
            CastPlaybackController.NO_STREAM_EXPLANATION,
            CastAvailability.unavailableExplanation(null)
        )
    }

    @Test
    fun `a streamed book's disabled affordance is not the local explanation`() {
        assertEquals(
            CastPlaybackController.NO_STREAM_EXPLANATION,
            CastAvailability.unavailableExplanation("https://lihtar.in.ua/audio/0.mp3")
        )
    }
}
