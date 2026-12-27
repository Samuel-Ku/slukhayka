package com.slukhayka.audiobooks.ui

import android.content.Context
import android.content.res.Configuration
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import com.slukhayka.audiobooks.data.db.AudiobookEntity
import com.slukhayka.audiobooks.data.db.ListeningStatEntity
import com.slukhayka.audiobooks.ui.library.LibraryBook
import com.slukhayka.audiobooks.ui.library.libraryHeaderBookCount
import com.slukhayka.audiobooks.ui.screens.ListeningStatsCard
import java.time.LocalDate
import java.util.Locale
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Render the production card with real locale resources; no screenshots or formatting facsimile. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LibraryStatisticsLocaleTest {
    @get:Rule val compose = createComposeRule()

    private fun book(id: String, key: String) = LibraryBook(
        book = AudiobookEntity(id = id, title = "Book", author = "Author", narrator = id,
            description = "", coverDrawableRes = 0, genre = "", sourceUrl = "local")
            .apply { mergeKey = key },
        progress = null, cumulativePositionSeconds = 0L, totalDurationSeconds = 0L
    )

    private fun render(language: String, duration: String, total: String, unknown: Boolean = false) {
        val base = ApplicationProvider.getApplicationContext<Context>()
        val configuration = Configuration(base.resources.configuration).apply { setLocale(Locale.forLanguageTag(language)) }
        val localized = base.createConfigurationContext(configuration)
        val known = listOf(book("voice-a", "same-work"), book("voice-b", "same-work"))
        // Missing identity is not evidence that two distinct entries are one Work.
        val books = if (unknown) known + book("unknown-a", "") + book("unknown-b", "") + book("unknown-a", "") else known
        val today = LocalDate.of(2026, 12, 27)
        val verified = 150L * 60L * 1_000L
        val rows = listOf(
            ListeningStatEntity(dateIso = today.minusDays(1).toString(), listenedSeconds = verified / 1_000,
                verifiedListenedMillis = verified),
            // Legacy unverified seconds must not inflate the rendered week.
            ListeningStatEntity(dateIso = today.toString(), listenedSeconds = 99_999)
        )
        compose.setContent {
            CompositionLocalProvider(LocalContext provides localized, LocalConfiguration provides configuration) {
                MaterialTheme {
                    ListeningStatsCard(rows, libraryHeaderBookCount(books), today = today)
                }
            }
        }
        compose.onNodeWithText(duration).assertExists()
        compose.onNodeWithText(total).assertExists()
        compose.onAllNodesWithText("2.5", substring = true).assertCountEquals(0)
        compose.onAllNodesWithText("2,5", substring = true).assertCountEquals(0)
    }

    @Test fun ukrainianCountsWorkAndRendersHoursMinutes() = render("uk", "2 год 30 хв", "1 книг")
    @Test fun polishCountsWorkAndRendersHoursMinutes() = render("pl", "2 godz. 30 min", "1 książek")
    @Test fun englishCountsWorkAndRendersHoursMinutes() = render("en", "2 h 30 min", "1 books")
    @Test fun ukrainianKeepsUnknownIdentitiesSeparate() = render("uk", "2 год 30 хв", "3 книг", unknown = true)
    @Test fun polishKeepsUnknownIdentitiesSeparate() = render("pl", "2 godz. 30 min", "3 książek", unknown = true)
    @Test fun englishKeepsUnknownIdentitiesSeparate() = render("en", "2 h 30 min", "3 books", unknown = true)
}
