package com.slukhayka.audiobooks.ui.snapshots

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.click
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.geometry.Offset
import com.slukhayka.audiobooks.ui.screens.NarrationRatingRow
import com.slukhayka.audiobooks.ui.theme.AudiobookTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * ADR-0023 (#348) — the narration-rating row states: honest absence without
 * votes and without a rater, visible average with votes, interactive own
 * stars wired through to the callback.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class NarrationRatingRowTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private fun setContent(
        average: Double?,
        voteCount: Int,
        ownRating: Int?,
        canRate: Boolean,
        onRate: (Int) -> Unit = {},
        onDeleteOwn: (() -> Unit)? = null
    ) {
        composeTestRule.setContent {
            AudiobookTheme(darkTheme = true) {
                Surface(color = MaterialTheme.colorScheme.background) {
                    NarrationRatingRow(
                        average = average,
                        voteCount = voteCount,
                        ownRating = ownRating,
                        canRate = canRate,
                        onRate = onRate,
                        onDeleteOwn = onDeleteOwn
                    )
                }
            }
        }
    }

    @Test
    fun no_votes_and_no_rater_renders_nothing() {
        setContent(average = null, voteCount = 0, ownRating = null, canRate = false)

        // The row returns early — neither its tag nor any star exists.
        composeTestRule.onNodeWithTag("rating_star_1").assertDoesNotExist()
    }

    @Test
    fun votes_show_the_average_and_count() {
        setContent(average = 3.5, voteCount = 2, ownRating = null, canRate = false)

        composeTestRule.onNodeWithTag("narration_rating_average").assertIsDisplayed()
    }

    @Test
    fun tapping_a_star_reports_that_rating() {
        var reported = -1
        setContent(average = null, voteCount = 0, ownRating = null, canRate = true, onRate = { reported = it })

        composeTestRule.onNodeWithTag("rating_star_4").performTouchInput { click() }

        assertEquals(4, reported)
    }

    @Test
    fun holding_and_dragging_previews_then_commits_the_last_star_once() {
        val changes = mutableListOf<Int>()
        setContent(null, 0, null, true, onRate = { changes.add(it) })
        val scale = composeTestRule.onNodeWithTag("narration_rating_own_stars")
        scale.performTouchInput {
            down(Offset(width * .1f, centerY))
            advanceEventTime(700)
            moveTo(Offset(width * .9f, centerY))
        }
        composeTestRule.waitForIdle()
        assertEquals(5f, scale.fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current)
        assertEquals(emptyList<Int>(), changes)
        scale.performTouchInput {
            moveTo(Offset(width * .3f, centerY))
            up()
        }
        composeTestRule.runOnIdle { assertEquals(listOf(2), changes) }
    }

    @Test
    fun scrolling_or_cancelling_restores_the_original_rating_without_writing() {
        val changes = mutableListOf<Int>()
        setContent(null, 0, 3, true, onRate = { changes.add(it) })
        val scale = composeTestRule.onNodeWithTag("narration_rating_own_stars")
        scale.performTouchInput {
            down(Offset(width * .1f, centerY))
            moveTo(Offset(width * .1f, -height.toFloat()))
            up()
        }
        scale.performTouchInput {
            down(center)
            moveTo(Offset(width * .9f, centerY))
            cancel()
        }
        composeTestRule.waitForIdle()
        assertEquals(3f, scale.fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current)
        assertEquals(emptyList<Int>(), changes)
    }

    @Test
    fun accessibility_can_choose_any_star_and_reselecting_does_not_write() {
        val changes = mutableListOf<Int>()
        setContent(null, 0, 3, true, onRate = { changes.add(it) })
        val scale = composeTestRule.onNodeWithTag("narration_rating_own_stars")
        scale.performTouchInput { click(center) }
        composeTestRule.runOnIdle { assertEquals(emptyList<Int>(), changes) }
        val choices = scale.fetchSemanticsNode().config[SemanticsActions.CustomActions]
        composeTestRule.runOnIdle { choices[2].action() }
        composeTestRule.runOnIdle { assertEquals(emptyList<Int>(), changes) }
        scale.performSemanticsAction(SemanticsActions.SetProgress) { it(3f) }
        scale.performSemanticsAction(SemanticsActions.SetProgress) { it(5f) }
        assertEquals(5, scale.fetchSemanticsNode().config[SemanticsActions.CustomActions].size)
        assertEquals(listOf(5), changes)
    }

    // #358: an own rating offers its removal; no own rating — no delete.
    @Test
    fun own_rating_shows_the_delete_action_and_fires_it() {
        var deleted = 0
        setContent(
            average = 4.0,
            voteCount = 3,
            ownRating = 4,
            canRate = true,
            onRate = {},
            onDeleteOwn = { deleted++ }
        )

        composeTestRule.onNodeWithTag("narration_rating_delete").performClick()

        assertEquals(1, deleted)
    }

    @Test
    fun without_own_rating_no_delete_action_exists() {
        setContent(average = 4.0, voteCount = 3, ownRating = null, canRate = true, onRate = {}, onDeleteOwn = {})

        composeTestRule.onNodeWithTag("narration_rating_delete").assertDoesNotExist()
    }
}
