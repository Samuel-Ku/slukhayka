package com.slukhayka.audiobooks.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.dp
import com.slukhayka.audiobooks.ui.screens.SettingsScreen
import com.slukhayka.audiobooks.ui.theme.AudiobookTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * #1873 — the settings list never leaves a row under the mini player.
 *
 * The mini player is the host's `bottomBar`, so it takes its height out of the
 * content rectangle. Two orders matter, and this test holds both:
 *  - the bar is already there when the screen opens (it is part of the
 *    viewport from the first layout), and
 *  - the bar appears while the listener is already at the end of the list (the
 *    viewport shrinks under a scroll offset that no longer reaches the end).
 *
 * The assertion is EXTERNAL — the last row's bottom against the bar's top, in
 * the root box — not "the list has padding N": any fix that keeps the row
 * readable passes, and a fix that merely moves the value around does not.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class, qualifiers = "uk-rUA-w411dp-h891dp-420dpi", sdk = [36])
class SettingsMiniPlayerClearanceTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    /** The last row the screen renders; it is the one the bar reaches first. */
    private val lastRowTag = "settings_AppLocale"
    private val barTag = "test_mini_player_slot"

    @Test
    fun `a bar present on entry leaves the last row above it`() {
        val barVisible = mutableStateOf(true)
        setSettings(barVisible)
        scrollToTheEnd()
        assertBarHoldsTheLastRow(barVisible)
    }

    @Test
    fun `a bar appearing after the list was read to the end leaves the last row above it`() {
        val barVisible = mutableStateOf(false)
        setSettings(barVisible)
        scrollToTheEnd()
        // The bar the host draws once audio starts: same slot, same height.
        composeTestRule.runOnIdle { barVisible.value = true }
        composeTestRule.waitForIdle()
        assertBarHoldsTheLastRow(barVisible)
    }

    private fun setSettings(barVisible: MutableState<Boolean>) {
        composeTestRule.setContent {
            AudiobookTheme {
                Scaffold(
                    bottomBar = {
                        if (barVisible.value) {
                            Box(
                                Modifier
                                    .fillMaxWidth()
                                    .height(MiniPlayerSlotHeight)
                                    .testTag(barTag)
                            )
                        }
                    }
                ) { padding ->
                    Box(Modifier.padding(padding)) {
                        SettingsScreen(onOpen = {})
                    }
                }
            }
        }
    }

    /** Swipes until the scroll container stops moving: the real end of the list. */
    private fun scrollToTheEnd() {
        repeat(8) {
            composeTestRule.onNodeWithTag("settings_screen").performTouchInput { swipeUp() }
            composeTestRule.waitForIdle()
        }
    }

    private fun assertBarHoldsTheLastRow(barVisible: MutableState<Boolean>) {
        assertTrue("the bar under test must be drawn", barVisible.value)
        val row = composeTestRule.onNodeWithTag(lastRowTag).getUnclippedBoundsInRoot()
        val bar = composeTestRule.onNodeWithTag(barTag).getUnclippedBoundsInRoot()
        composeTestRule.onNodeWithTag(lastRowTag).assertIsDisplayed()
        assertTrue(
            "the last row ends at ${row.bottom} but the mini player starts at ${bar.top}",
            row.bottom.value <= bar.top.value + 0.5f
        )
    }

    private companion object {
        /**
         * The mini player slot: the 64 dp bar plus its own 8 dp vertical
         * insets, i.e. exactly the clearance the direction gives it. The
         * number is the production surface's, not a convenient one.
         */
        val MiniPlayerSlotHeight = 80.dp
    }
}
