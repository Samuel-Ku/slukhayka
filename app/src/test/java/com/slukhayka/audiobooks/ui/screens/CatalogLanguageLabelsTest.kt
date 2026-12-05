package com.slukhayka.audiobooks.ui.screens

import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Spec slk-20261202-371b33 — catalog language names render in the App Locale
 * (not the content language's own locale), mirroring contentLanguageDisplayName.
 */
class CatalogLanguageLabelsTest {

    @Test
    fun `english app locale renders catalog language names in english`() {
        assertEquals("Ukrainian", catalogLanguageDisplayName("uk", Locale.forLanguageTag("en")))
        assertEquals("German", catalogLanguageDisplayName("de", Locale.forLanguageTag("en")))
    }

    @Test
    fun `ukrainian app locale renders catalog language names in ukrainian`() {
        assertEquals("Українська", catalogLanguageDisplayName("uk", Locale.forLanguageTag("uk")))
        assertEquals("Німецька", catalogLanguageDisplayName("de", Locale.forLanguageTag("uk")))
    }

    @Test
    fun `an unrecognized tag degrades to its own code`() {
        assertEquals("xx", catalogLanguageDisplayName("xx", Locale.forLanguageTag("uk")))
    }
}
