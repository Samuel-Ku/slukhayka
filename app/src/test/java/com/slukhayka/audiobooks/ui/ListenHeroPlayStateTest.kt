package com.slukhayka.audiobooks.ui

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.slukhayka.audiobooks.R
import com.slukhayka.audiobooks.testing.TestDataFactory
import com.slukhayka.audiobooks.ui.screens.ListenHeroCard
import com.slukhayka.audiobooks.ui.theme.AudiobookTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * #1996 — the Listen hero is the transport on the «Слухати» tab (there is no
 * mini-player there). Playing the hero book must turn its action into pause;
 * a paused hero keeps resume.
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "uk-rUA", sdk = [36])
class ListenHeroPlayStateTest {

    @get:Rule
    val compose = createComposeRule()

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val book = TestDataFactory.dataBooks().first()
    private val progress = TestDataFactory.seedPlaybackProgress(
        audiobooks = listOf(book),
        chapterIndex = 1,
        positionSeconds = 300L
    ).first()

    private fun showHero(
        isPlaying: Boolean,
        onResumeClick: () -> Unit,
        onPauseClick: () -> Unit,
    ) {
        compose.setContent {
            AudiobookTheme(darkTheme = true) {
                Box {
                    ListenHeroCard(
                        book = book,
                        progress = progress,
                        cumulativePositionSeconds = 900L,
                        isPlaying = isPlaying,
                        onResumeClick = onResumeClick,
                        onPauseClick = onPauseClick,
                        onBookClick = {},
                    )
                }
            }
        }
    }

    @Test
    fun `playing the hero book exposes pause label and pauses on click`() {
        var resumeClicks = 0
        var pauseClicks = 0
        showHero(
            isPlaying = true,
            onResumeClick = { resumeClicks++ },
            onPauseClick = { pauseClicks++ },
        )

        val pauseLabel = app.getString(R.string.a11y_pause_work, book.title)
        compose.onNodeWithTag("hero_play")
            .assertContentDescriptionEquals(pauseLabel)
            .performClick()
        compose.waitForIdle()

        compose.onNodeWithContentDescription(pauseLabel).assertExists()
        compose.onNodeWithContentDescription(
            app.getString(R.string.a11y_resume_work, book.title)
        ).assertDoesNotExist()
        assertEquals("playing hero must not take the resume path", 0, resumeClicks)
        assertEquals("playing hero click must pause", 1, pauseClicks)
    }

    @Test
    fun `paused hero book keeps the resume label and click`() {
        var resumeClicks = 0
        var pauseClicks = 0
        showHero(
            isPlaying = false,
            onResumeClick = { resumeClicks++ },
            onPauseClick = { pauseClicks++ },
        )

        val resumeLabel = app.getString(R.string.a11y_resume_work, book.title)
        compose.onNodeWithTag("hero_play")
            .assertContentDescriptionEquals(resumeLabel)
            .performClick()
        compose.waitForIdle()

        compose.onNodeWithContentDescription(resumeLabel).assertExists()
        compose.onNodeWithContentDescription(
            app.getString(R.string.a11y_pause_work, book.title)
        ).assertDoesNotExist()
        assertEquals("paused hero click must resume", 1, resumeClicks)
        assertEquals("paused hero must not take the pause path", 0, pauseClicks)
    }
}
