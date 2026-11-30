package com.slukhayka.audiobooks.ui.screens

import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Spec-51 (#742) — the wider catalogue renders through platform display names
 * in the App Locale (no 48-language resource duplication), and a tag the
 * platform cannot name degrades to its own code — never a blank row.
 */
class ContentLanguageLabelsTest {

    @Test
    fun `the wider languages render in the given locale`() {
        assertEquals("Німецька", contentLanguageDisplayName("de", Locale.forLanguageTag("uk")))
        assertEquals("German", contentLanguageDisplayName("de", Locale.forLanguageTag("en")))
    }

    @Test
    fun `an unrecognized tag degrades to its own code`() {
        assertEquals("xx", contentLanguageDisplayName("xx", Locale.forLanguageTag("uk")))
    }

    // #1773 AC-1 / US5: the chip's code is mechanical for every language; the
    // one written exception is Ukrainian, which AC-1 names «UA» (not the
    // language subtag «UK»). A wider catalog language keeps its own code
    // instead of falling back to a globe with no code.
    @Test
    fun `the chip code is the upper-cased primary subtag`() {
        assertEquals("UA", contentLanguageCode("uk"))
        assertEquals("EN", contentLanguageCode("en"))
        assertEquals("DE", contentLanguageCode("de"))
        assertEquals("ZH", contentLanguageCode("zh-Hant"))
        assertEquals("DE", contentLanguageCode("de_DE"))
    }

    @Test
    fun `an unrecognized tag keeps its own upper-cased code`() {
        assertEquals("XX", contentLanguageCode("xx"))
    }
}
