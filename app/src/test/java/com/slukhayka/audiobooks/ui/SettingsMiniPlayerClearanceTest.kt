package com.slukhayka.audiobooks.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.slukhayka.audiobooks.ui.components.TabSaveableHost
import com.slukhayka.audiobooks.ui.screens.SettingsScreen
import com.slukhayka.audiobooks.ui.theme.AudiobookTheme
import kotlin.math.abs
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * #1873/#1765 — the settings list never leaves a row under the mini player.
 *
 * The mini player is the host's `bottomBar`, so it takes its height out of the
 * content rectangle, and a larger text scale grows the list itself. The orders
 * that matter:
 *  - the bar is already there when the screen opens (it is part of the
 *    viewport from the first layout),
 *  - the bar appears while the listener is already at the end of the list (the
 *    viewport shrinks under a scroll offset that no longer reaches the end),
 *  - both happen together (viewport shrink plus content reflow) or the text
 *    reflows at the end with the bar already present,
 *  - the list keeps its end through repeated changes and does not jump to the
 *    end while the listener is reading in the middle.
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

    @Test
    @Config(qualifiers = "uk-rUA-w320dp-h568dp-320dpi", sdk = [36])
    fun `a bar appearing together with larger text keeps the last row above it`() {
        val barVisible = mutableStateOf(false)
        val fontScale = mutableStateOf(1f)
        setSettings(barVisible, fontScale)
        scrollToTheEnd()
        assertLastRowReadable(miniPlayerVisible = false)

        composeTestRule.runOnIdle {
            barVisible.value = true
            fontScale.value = 2f
        }
        composeTestRule.waitForIdle()

        assertLastRowReadable(miniPlayerVisible = true)
    }

    @Test
    @Config(qualifiers = "uk-rUA-w320dp-h568dp-320dpi", sdk = [36])
    fun `larger text at the end with the bar already present keeps the last row above it`() {
        val barVisible = mutableStateOf(true)
        val fontScale = mutableStateOf(1f)
        setSettings(barVisible, fontScale)
        scrollToTheEnd()
        assertLastRowReadable(miniPlayerVisible = true)

        composeTestRule.runOnIdle { fontScale.value = 2f }
        composeTestRule.waitForIdle()

        assertLastRowReadable(miniPlayerVisible = true)
    }

    @Test
    @Config(qualifiers = "uk-rUA-w320dp-h568dp-320dpi", sdk = [36])
    fun `a bar appearing while the list is mid-read does not jump to the end`() {
        val barVisible = mutableStateOf(false)
        val fontScale = mutableStateOf(2f)
        setSettings(barVisible, fontScale)
        scrollToTheEnd()
        val backStep = with(composeTestRule.density) { 150.dp.toPx() }
        composeTestRule.onNodeWithTag("settings_screen").performTouchInput {
            swipe(center, center + Offset(0f, backStep), durationMillis = 800)
        }
        composeTestRule.waitForIdle()
        val before = composeTestRule.onNodeWithTag(lastRowTag).getUnclippedBoundsInRoot()
        val viewportBefore = composeTestRule.onNodeWithTag("settings_screen").getUnclippedBoundsInRoot()
        assertTrue(
            "the test must start in the middle, not at the end: row ends at ${before.bottom}, " +
                "viewport at ${viewportBefore.bottom}",
            before.bottom.value > viewportBefore.bottom.value + 0.5f
        )

        composeTestRule.runOnIdle { barVisible.value = true }
        composeTestRule.waitForIdle()

        val after = composeTestRule.onNodeWithTag(lastRowTag).getUnclippedBoundsInRoot()
        val bar = composeTestRule.onNodeWithTag(barTag).getUnclippedBoundsInRoot()
        assertTrue(
            "the last row must stay off-screen: before ${before.bottom}, after ${after.bottom}, " +
                "bar starts at ${bar.top}",
            after.bottom.value > bar.top.value + 0.5f
        )
        assertTrue(
            "the scroll must not move on a viewport change while mid-read: before ${before.bottom}, " +
                "after ${after.bottom}",
            abs(after.bottom.value - before.bottom.value) <= 0.5f
        )
    }

    @Test
    @Config(qualifiers = "uk-rUA-w320dp-h568dp-320dpi", sdk = [36])
    fun `repeated bar and text-size changes keep the last row reachable at the end`() {
        val barVisible = mutableStateOf(false)
        val fontScale = mutableStateOf(1f)
        setSettings(barVisible, fontScale)
        scrollToTheEnd()
        assertLastRowReadable(miniPlayerVisible = false)

        composeTestRule.runOnIdle {
            barVisible.value = true
            fontScale.value = 2f
        }
        composeTestRule.waitForIdle()
        assertLastRowReadable(miniPlayerVisible = true)

        composeTestRule.runOnIdle {
            barVisible.value = false
            fontScale.value = 1f
        }
        composeTestRule.waitForIdle()
        assertLastRowReadable(miniPlayerVisible = false)

        composeTestRule.runOnIdle {
            barVisible.value = true
            fontScale.value = 2f
        }
        composeTestRule.waitForIdle()
        assertLastRowReadable(miniPlayerVisible = true)

        composeTestRule.runOnIdle { barVisible.value = false }
        composeTestRule.waitForIdle()
        assertLastRowReadable(miniPlayerVisible = false)
    }

    @Test
    @Config(qualifiers = "uk-rUA-w320dp-h568dp-320dpi", sdk = [36])
    fun `a restored end re-anchors when the bar appeared while the tab was away`() {
        val showSettings = mutableStateOf(true)
        val barVisible = mutableStateOf(false)
        val fontScale = mutableStateOf(1f)
        setSettingsInTab(showSettings, barVisible, fontScale)
        scrollToTheEnd()
        assertLastRowReadable(miniPlayerVisible = false)

        composeTestRule.runOnIdle { showSettings.value = false }
        composeTestRule.waitForIdle()
        composeTestRule.runOnIdle { barVisible.value = true }
        composeTestRule.waitForIdle()
        composeTestRule.runOnIdle { showSettings.value = true }
        composeTestRule.waitForIdle()

        assertLastRowReadable(miniPlayerVisible = true)
    }

    @Test
    @Config(qualifiers = "uk-rUA-w320dp-h568dp-320dpi", sdk = [36])
    fun `a restored end re-anchors when text grew while the tab was away`() {
        val showSettings = mutableStateOf(true)
        val barVisible = mutableStateOf(false)
        val fontScale = mutableStateOf(1f)
        setSettingsInTab(showSettings, barVisible, fontScale)
        scrollToTheEnd()
        assertLastRowReadable(miniPlayerVisible = false)

        composeTestRule.runOnIdle { showSettings.value = false }
        composeTestRule.waitForIdle()
        composeTestRule.runOnIdle { fontScale.value = 2f }
        composeTestRule.waitForIdle()
        composeTestRule.runOnIdle { showSettings.value = true }
        composeTestRule.waitForIdle()

        assertLastRowReadable(miniPlayerVisible = false)
    }

    @Test
    @Config(qualifiers = "uk-rUA-w320dp-h568dp-320dpi", sdk = [36])
    fun `a restored mid-list offset stays off-screen when the bar appeared while away`() {
        val showSettings = mutableStateOf(true)
        val barVisible = mutableStateOf(false)
        val fontScale = mutableStateOf(1f)
        setSettingsInTab(showSettings, barVisible, fontScale)
        scrollToTheEnd()
        val backStep = with(composeTestRule.density) { 150.dp.toPx() }
        composeTestRule.onNodeWithTag("settings_screen").performTouchInput {
            swipe(center, center + Offset(0f, backStep), durationMillis = 800)
        }
        composeTestRule.waitForIdle()
        val before = composeTestRule.onNodeWithTag(lastRowTag).getUnclippedBoundsInRoot()
        val viewportBefore = composeTestRule.onNodeWithTag("settings_screen").getUnclippedBoundsInRoot()
        assertTrue(
            "the test must start in the middle, not at the end: row ends at ${before.bottom}, " +
                "viewport at ${viewportBefore.bottom}",
            before.bottom.value > viewportBefore.bottom.value + 0.5f
        )

        composeTestRule.runOnIdle { showSettings.value = false }
        composeTestRule.waitForIdle()
        composeTestRule.runOnIdle { barVisible.value = true }
        composeTestRule.waitForIdle()
        composeTestRule.runOnIdle { showSettings.value = true }
        composeTestRule.waitForIdle()

        val after = composeTestRule.onNodeWithTag(lastRowTag).getUnclippedBoundsInRoot()
        val bar = composeTestRule.onNodeWithTag(barTag).getUnclippedBoundsInRoot()
        assertTrue(
            "the last row must stay off-screen: before ${before.bottom}, after ${after.bottom}, " +
                "bar starts at ${bar.top}",
            after.bottom.value > bar.top.value + 0.5f
        )
        assertTrue(
            "a restored mid-list offset must not move on its own: before ${before.bottom}, " +
                "after ${after.bottom}",
            abs(after.bottom.value - before.bottom.value) <= 0.5f
        )
    }

    @Test
    @Config(qualifiers = "uk-rUA-w320dp-h568dp-320dpi", sdk = [36])
    fun `a clean start with a bar and larger text does not jump to the end`() {
        val barVisible = mutableStateOf(true)
        val fontScale = mutableStateOf(2f)
        setSettings(barVisible, fontScale)

        composeTestRule.onNodeWithTag("settings_Profile").assertIsDisplayed()
        val row = composeTestRule.onNodeWithTag(lastRowTag).getUnclippedBoundsInRoot()
        val screen = composeTestRule.onNodeWithTag("settings_screen").getUnclippedBoundsInRoot()
        assertTrue(
            "the clean start must stay at the top: last row ends at ${row.bottom}, " +
                "viewport ends at ${screen.bottom}",
            row.bottom.value > screen.bottom.value + 0.5f
        )
    }

    @Test
    @Config(qualifiers = "uk-rUA-w320dp-h568dp-320dpi", sdk = [36])
    fun `a max change during an active drag keeps the collector alive and pins after release`() {
        val barVisible = mutableStateOf(false)
        val fontScale = mutableStateOf(1f)
        val dragArmed = mutableStateOf(false)
        setSettings(barVisible, fontScale, barAfterDragMoves = 1, dragArmed = dragArmed)
        scrollToTheEnd()
        assertLastRowReadable(miniPlayerVisible = false)

        composeTestRule.runOnIdle { dragArmed.value = true }
        composeTestRule.onNodeWithTag("settings_screen").performTouchInput {
            val step = with(density) { 20.dp.toPx() }
            down(center)
            moveBy(Offset(0f, -step))
            advanceEventTime(1_000)
            up()
        }
        composeTestRule.waitForIdle()

        assertTrue("the bar must appear while the finger is still down", barVisible.value)
        assertLastRowReadable(miniPlayerVisible = true)

        composeTestRule.runOnIdle { fontScale.value = 2f }
        composeTestRule.waitForIdle()
        assertLastRowReadable(miniPlayerVisible = true)
    }

    @Test
    @Config(qualifiers = "uk-rUA-w320dp-h568dp-320dpi", sdk = [36])
    fun `a max change during a drag away does not interrupt the gesture or yank the list`() {
        val barVisible = mutableStateOf(false)
        val fontScale = mutableStateOf(1f)
        val dragArmed = mutableStateOf(false)
        setSettings(barVisible, fontScale, barAfterDragMoves = 1, dragArmed = dragArmed)
        scrollToTheEnd()
        assertLastRowReadable(miniPlayerVisible = false)
        val before = composeTestRule.onNodeWithTag(lastRowTag).getUnclippedBoundsInRoot().bottom.value

        composeTestRule.runOnIdle { dragArmed.value = true }
        composeTestRule.onNodeWithTag("settings_screen").performTouchInput {
            val upStep = with(density) { 20.dp.toPx() }
            val downStep = with(density) { 160.dp.toPx() }
            down(center)
            moveBy(Offset(0f, -upStep))
            advanceEventTime(1_000)
            moveBy(Offset(0f, downStep))
            advanceEventTime(1_000)
            up()
        }
        composeTestRule.waitForIdle()

        assertTrue("the bar must appear while the finger is still down", barVisible.value)
        val after = composeTestRule.onNodeWithTag(lastRowTag).getUnclippedBoundsInRoot().bottom.value
        val barTop = composeTestRule.onNodeWithTag(barTag).getUnclippedBoundsInRoot().top.value
        val moved = with(composeTestRule.density) { 50.dp.toPx() }
        assertTrue(
            "the drag must continue after the max change: before $before, after $after",
            after - before > moved
        )
        assertTrue(
            "the list must not be yanked back to the end: row ends at $after, bar starts at $barTop",
            after > barTop + 0.5f
        )
    }

    private fun setSettingsInTab(
        showSettings: MutableState<Boolean>,
        barVisible: MutableState<Boolean>,
        fontScale: MutableState<Float> = mutableStateOf(1f),
    ) {
        composeTestRule.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density.density, fontScale = fontScale.value)
            ) {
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
                            TabSaveableHost(
                                tabKey = if (showSettings.value) "SETTINGS" else "OTHER"
                            ) {
                                if (showSettings.value) {
                                    SettingsScreen(onOpen = {})
                                } else {
                                    Box(
                                        Modifier
                                            .fillMaxWidth()
                                            .height(10.dp)
                                            .testTag("other_tab")
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    private fun setSettings(
        barVisible: MutableState<Boolean>,
        fontScale: MutableState<Float> = mutableStateOf(1f),
        barAfterDragMoves: Int? = null,
        dragArmed: MutableState<Boolean> = mutableStateOf(true),
    ) {
        composeTestRule.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density.density, fontScale = fontScale.value)
            ) {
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
                        Box(
                            Modifier
                                .padding(padding)
                                .then(
                                    if (barAfterDragMoves == null) {
                                        Modifier
                                    } else {
                                        Modifier.pointerInput(barAfterDragMoves) {
                                            awaitPointerEventScope {
                                                var moved = 0
                                                while (!barVisible.value) {
                                                    val event = awaitPointerEvent(PointerEventPass.Initial)
                                                    val change = event.changes.firstOrNull { it.pressed }
                                                        ?: continue
                                                    if (!dragArmed.value) continue
                                                    if (change.positionChange() == Offset.Zero) continue
                                                    moved++
                                                    if (moved >= barAfterDragMoves) {
                                                        barVisible.value = true
                                                    }
                                                }
                                            }
                                        }
                                    }
                                )
                        ) {
                            SettingsScreen(onOpen = {})
                        }
                    }
                }
            }
        }
    }

    /** Swipes until the scroll container stops moving: the real end of the list. */
    private fun scrollToTheEnd() {
        var previousBottom = Float.NaN
        repeat(40) {
            composeTestRule.onNodeWithTag("settings_screen").performTouchInput { swipeUp() }
            composeTestRule.waitForIdle()
            val bottom = composeTestRule.onNodeWithTag(lastRowTag).getUnclippedBoundsInRoot().bottom.value
            if (abs(bottom - previousBottom) < 0.05f) return
            previousBottom = bottom
        }
        error("the settings list did not reach its end within 40 swipes; last row bottom=$previousBottom")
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

    private fun assertLastRowReadable(miniPlayerVisible: Boolean) {
        val row = composeTestRule.onNodeWithTag(lastRowTag).getUnclippedBoundsInRoot()
        val screen = composeTestRule.onNodeWithTag("settings_screen").getUnclippedBoundsInRoot()
        if (miniPlayerVisible) {
            val bar = composeTestRule.onNodeWithTag(barTag).getUnclippedBoundsInRoot()
            assertTrue(
                "the last row ends at ${row.bottom} but the mini player starts at ${bar.top}",
                row.bottom.value <= bar.top.value + 0.5f
            )
            assertTrue(
                "the last row ends at ${row.bottom} but the settings viewport ends at ${screen.bottom}",
                row.bottom.value <= screen.bottom.value + 0.5f
            )
        } else {
            assertTrue(
                "the hidden mini player slot must not be drawn",
                composeTestRule.onAllNodesWithTag(barTag).fetchSemanticsNodes().isEmpty()
            )
            assertTrue(
                "the last row ends at ${row.bottom} but the screen ends at ${screen.bottom}",
                row.bottom.value <= screen.bottom.value + 0.5f
            )
        }
        composeTestRule.onNodeWithTag(lastRowTag).assertIsDisplayed()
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
