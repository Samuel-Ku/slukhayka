package com.slukhayka.audiobooks.ui.screens

import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Test

class CatalogLanguageLabelLocaleTest {
    @Test
    fun `catalog language names render in the given app locale`() {
        assertEquals("німецька", catalogLanguageLabel("de", Locale.forLanguageTag("uk")))
        assertEquals("German", catalogLanguageLabel("de", Locale.forLanguageTag("en")))
    }

    @Test
    fun `an unrecognized tag degrades to its own code`() {
        assertEquals("xx", catalogLanguageLabel("xx", Locale.forLanguageTag("uk")))
    }
}