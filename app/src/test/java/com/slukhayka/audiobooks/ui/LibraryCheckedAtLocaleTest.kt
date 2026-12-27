package com.slukhayka.audiobooks.ui

import com.slukhayka.audiobooks.ui.screens.formatCheckedAt
import java.util.Locale
import java.util.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Test

class LibraryCheckedAtLocaleTest {

    @Test
    fun checkedDateUsesTheLanguageChosenByTheApp() {
        val deviceLocale = Locale.getDefault()
        val timeZone = TimeZone.getDefault()
        val uk = Locale.forLanguageTag("uk-UA")
        try {
            TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
            Locale.setDefault(uk)

            assertEquals("5 Dec, 14:30", formatCheckedAt(1_701_786_600_000L, Locale.US))
            assertEquals("5 gru, 14:30", formatCheckedAt(1_701_786_600_000L, Locale.forLanguageTag("pl-PL")))
            assertEquals("5 груд., 14:30", formatCheckedAt(1_701_786_600_000L, uk))
            assertEquals("5 груд., 14:30", formatCheckedAt(1_701_786_600_000L, Locale.getDefault()))
            assertEquals("", formatCheckedAt(0L, Locale.US))
        } finally {
            TimeZone.setDefault(timeZone)
            Locale.setDefault(deviceLocale)
        }
    }
}
