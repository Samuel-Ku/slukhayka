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

    // #1773 AC-1 / US5: the chip's code is the BCP-47 primary subtag, upper-cased
    // mechanically — not a curated uk/en list — and a wider catalog language keeps
    // its own code instead of falling back to a globe with no code.
    @Test
    fun `the chip code is the upper-cased BCP-47 primary subtag`() {
        assertEquals("UK", contentLanguageCode("uk"))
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
