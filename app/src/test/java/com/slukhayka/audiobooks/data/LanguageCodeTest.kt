package com.slukhayka.audiobooks.data

import org.junit.Assert.assertEquals
import org.junit.Test

/** Only known language claims normalize; unknown claims stay absent. */
class LanguageCodeTest {

    @Test
    fun `known language names and aliases normalize to their primary tag`() {
        val cases = listOf(
            "English" to "en", "english" to "en", "EN" to "en", "eng" to "en",
            "en-US" to "en", "en_US" to "en", " en " to "en",
            "Ukrainian" to "uk", "ukrainian" to "uk", "ukr" to "uk",
            "uk-UA" to "uk", "uk" to "uk",
            "German" to "de", "deu" to "de", "de-DE" to "de",
            "French" to "fr", "fra" to "fr", "Spanish" to "es",
            "Russian" to "ru", "Polish" to "pl", "Italian" to "it", "Chinese" to "zh",
            // LibriVox vocabulary and the archive mirror's ISO-639-2/B aliases.
            "Afrikaans" to "af", "Bengali" to "bn", "Esperanto" to "eo",
            "Finnish" to "fi", "Latin" to "la", "Persian" to "fa",
            "Tagalog" to "tl", "Welsh" to "cy", "Yiddish" to "yi",
            "ice" to "is", "per" to "fa", "wel" to "cy", "lat" to "la"
        )

        cases.forEach { (claim, expected) -> assertEquals(claim, expected, LanguageCode.normalize(claim)) }
    }

    @Test
    fun `unknown and blank claims remain absent`() {
        listOf(null, "", "  ", "Klingon", "??? ", "xx", "Ukrainian Canadian", "Multilingual")
            .forEach { claim -> assertEquals(claim, null, LanguageCode.normalize(claim)) }
    }
}
