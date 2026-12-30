package com.slukhayka.audiobooks.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.junit4.createComposeRule
import com.slukhayka.audiobooks.data.db.AudiobookEntity
import com.slukhayka.audiobooks.testing.TestDataFactory
import com.slukhayka.audiobooks.ui.screens.ListenHeroCard
import com.slukhayka.audiobooks.ui.screens.RecentlyListenedRow
import com.slukhayka.audiobooks.ui.theme.AudiobookTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * #1353 — an unknown duration is not "0 %".
 *
 * `ListenHeroCard` and `RecentlyListenedRow` used to draw a
 * `LinearProgressIndicator` unconditionally, with `progressFraction = 0f` when
 * `totalDurationSeconds == 0`, and without `clearAndSetSemantics`. A screen
 * reader therefore announced `ProgressBarRangeInfo` = 0 % for a book whose
 * duration is simply not known — a fact stated where there is no fact.
 *
 * Both sides are pinned: the bar is absent when the total is unknown, and it is
 * present when the total is known. Without the second assertion a test that
 * only checks "no bar" would pass even if the bars had been deleted outright.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class, qualifiers = "uk-rUA", sdk = [36])
class ListenUnknownDurationBarTest {

    @get:Rule
    val compose = createComposeRule()

    private val book = TestDataFactory.dataBooks().first()
    private val progress = TestDataFactory.seedPlaybackProgress(
        audiobooks = listOf(book),
        chapterIndex = 1,
        positionSeconds = 300L
    ).first()

    /**
     * The semantics node a screen reader turns into "0 %". Counting it counts
     * what is announced, not what is drawn — an empty track would still announce
     * zero, and a bar removed from the tree announces nothing.
     */
    private fun progressBars() = compose.onAllNodes(
        SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo)
    )

    @Composable
    private fun theme(content: @Composable () -> Unit) {
        AudiobookTheme(darkTheme = true) { content() }
    }

    @Composable
    private fun hero(book: AudiobookEntity, positionSeconds: Long = 900L) {
        ListenHeroCard(
            book = book,
            progress = progress,
            cumulativePositionSeconds = positionSeconds,
            onResumeClick = {},
            onBookClick = {}
        )
    }

    @Composable
    private fun recentRow(book: AudiobookEntity) {
        RecentlyListenedRow(
            book = book,
            progress = progress,
            cumulativePositionSeconds = 900L,
            onClick = {},
            onPlayClick = {}
        )
    }

    @Test
    fun aHeroWithoutDurationDrawsNoBar() {
        compose.setContent { theme { hero(book.copy(totalDurationSeconds = 0L)) } }
        compose.onNodeWithText("Прослухано 15 хв").assertExists()
        progressBars().assertCountEquals(0)
    }

    @Test
    @Config(qualifiers = "uk-rUA-w390dp-h844dp")
    fun bookProgressNamesItsScopeFromTheBeginningToTheEnd() = checkProgressLabels(compact = false)

    @Test
    @Config(qualifiers = "uk-rUA-w320dp-h480dp")
    fun compactHeroNamesTheBookProgressOnItsOwnLine() = checkProgressLabels(compact = true)

    private fun checkProgressLabels(compact: Boolean) {
        val position = mutableLongStateOf(0L)
        compose.setContent {
            theme { hero(book.copy(totalDurationSeconds = 10_000L), position.longValue) }
        }

        val card = compose.onNodeWithContentDescription("Відкрити книгу: ${book.title}")
        for ((seconds, expectedPercent) in listOf(0L to 0, 5299L to 52, 5300L to 53, 8400L to 84, 10_000L to 100)) {
            compose.runOnIdle { position.longValue = seconds }
            val label = if (compact) "Прослухано $expectedPercent%" else "$expectedPercent%"
            compose.onNodeWithText(label).assertExists()
            card.assert(SemanticsMatcher.expectValue(
                SemanticsProperties.StateDescription,
                "Прогрес книжки: Прослухано $expectedPercent%",
            ))
        }
    }

    @Test
    fun aHeroWithDurationDrawsItsBar() {
        compose.setContent { theme { hero(book) } }
        progressBars().assertCountEquals(1)
    }

    @Test
    fun aRecentRowWithoutDurationDrawsNoBar() {
        compose.setContent { theme { recentRow(book.copy(totalDurationSeconds = 0L)) } }
        progressBars().assertCountEquals(0)
    }

    @Test
    fun aRecentRowWithDurationDrawsItsBar() {
        compose.setContent { theme { recentRow(book) } }
        progressBars().assertCountEquals(1)
    }
}
