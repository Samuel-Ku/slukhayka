package com.slukhayka.audiobooks.ui

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import com.slukhayka.audiobooks.data.availability.AvailabilityStatus
import com.slukhayka.audiobooks.data.availability.AvailabilityView
import com.slukhayka.audiobooks.data.db.AudiobookEntity
import com.slukhayka.audiobooks.testing.EnglishChromeWalk
import com.slukhayka.audiobooks.ui.library.buildLibraryBooks
import com.slukhayka.audiobooks.ui.screens.LibraryBookCard
import com.slukhayka.audiobooks.ui.theme.AudiobookTheme
import java.util.Locale
import java.util.TimeZone
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "en-rUS", sdk = [36])
class LibraryAvailabilityDateLocaleTest {

    @get:Rule
    val compose = createComposeRule()

    @Test
    fun checkedDateUsesEnglishAppLocaleInVisibleAndSpokenLabels() {
        val deviceLocale = Locale.getDefault()
        val timeZone = TimeZone.getDefault()
        try {
            // The resources stay EN via the pinned configuration, while JVM
            // date formatting would default to the Ukrainian device locale.
            Locale.setDefault(Locale.forLanguageTag("uk-UA"))
            TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
            assertAvailabilityLabelVisibleAndSpoken("No sources found · checked 5 Dec, 14:30")
            EnglishChromeWalk.assertNoCyrillic(compose, "library availability")
        } finally {
            TimeZone.setDefault(timeZone)
            Locale.setDefault(deviceLocale)
        }
    }

    @Test
    @Config(qualifiers = "pl-rPL", sdk = [36])
    fun checkedDateUsesPolishAppLocaleInVisibleAndSpokenLabels() {
        val deviceLocale = Locale.getDefault()
        val timeZone = TimeZone.getDefault()
        try {
            Locale.setDefault(Locale.US)
            TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
            assertAvailabilityLabelVisibleAndSpoken("Nie znaleziono źródeł · sprawdzono 5 gru, 14:30")
        } finally {
            TimeZone.setDefault(timeZone)
            Locale.setDefault(deviceLocale)
        }
    }

    @Test
    @Config(qualifiers = "uk-rUA", sdk = [36])
    fun checkedDateUsesUkrainianAppLocaleInVisibleAndSpokenLabels() {
        val deviceLocale = Locale.getDefault()
        val timeZone = TimeZone.getDefault()
        try {
            Locale.setDefault(Locale.US)
            TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
            assertAvailabilityLabelVisibleAndSpoken("Джерел не знайдено · перевірено 5 груд., 14:30")
        } finally {
            TimeZone.setDefault(timeZone)
            Locale.setDefault(deviceLocale)
        }
    }

    private fun assertAvailabilityLabelVisibleAndSpoken(expectedLabel: String) {
        val book = buildLibraryBooks(
            books = listOf(
                AudiobookEntity(
                    id = "unavailable-book",
                    title = "Dune",
                    author = "Frank Herbert",
                    narrator = "A Narrator",
                    description = "",
                    coverDrawableRes = 0,
                    genre = "fiction",
                    sourceUrl = "",
                    totalDurationSeconds = 36_000L,
                    totalChapters = 0
                )
            ),
            progressList = emptyList(),
            chaptersByBook = emptyMap()
        ).single()
        compose.setContent {
            AudiobookTheme(darkTheme = true) {
                LibraryBookCard(
                    book = book,
                    grid = false,
                    onClick = {},
                    availability = AvailabilityView(AvailabilityStatus.NOT_FOUND, "", 1_701_786_600_000L)
                )
            }
        }

        compose.onNodeWithText(expectedLabel, useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("library_book_item_${book.book.id}").assert(
            SemanticsMatcher("the availability label is part of the spoken state") { node ->
                node.config.getOrNull(SemanticsProperties.StateDescription)?.contains(expectedLabel) == true
            }
        )
    }
}
