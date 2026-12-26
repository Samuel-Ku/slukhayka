package com.slukhayka.audiobooks.ui.components.paperink

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.slukhayka.audiobooks.AppBottomBar
import com.slukhayka.audiobooks.player.PlayerState
import com.slukhayka.audiobooks.testing.TestDataFactory
import com.slukhayka.audiobooks.ui.SelectedTab
import com.slukhayka.audiobooks.ui.components.MiniPlayerBar
import com.slukhayka.audiobooks.ui.theme.AudiobookTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * F13 of the 2026-10-28 device audit — the bar wrapped its labels in a
 * `LocalDensity` with `fontScale.coerceAtMost(1.3f)`, so a reader who asked
 * for 200 % got 130 % labels (and §7 of the direction forbids clipping the
 * scale). The bar's two-row layout is the accessible answer; the labels now
 * follow the reader.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "uk-rUA-w411dp-h891dp", sdk = [35])
class PaperInkNavigationLargeTextTest {

    @get:Rule
    val compose = createComposeRule()

    private val tabTags = listOf("tab_listen", "tab_explore", "tab_library")

    @Test
    fun `labels follow two hundred percent text without ellipsis`() {
        assertLabelsNotEllipsized(fontScale = 2f)
    }

    @Test
    fun `labels follow one hundred fifty percent text without ellipsis`() {
        assertLabelsNotEllipsized(fontScale = 1.5f)
    }

    @Test
    fun `labels at normal text stay one line`() {
        showBar(fontScale = 1f)
        tabTags.forEach { tag ->
            val layout = labelLayout(tag)
            assertEquals(1, layout.lineCount)
            assertEquals(false, layout.isLineEllipsized(0))
        }
    }

    private fun assertLabelsNotEllipsized(fontScale: Float) {
        showBar(fontScale, widthDp = 320)
        val targets = tabTags + listOf("mini_player_summary", "mini_player_rewind", "mini_player_play_pause")
        val bounds = targets.map { tag ->
            compose.onNodeWithTag(tag)
                .assertIsDisplayed()
                .assertHasClickAction()
                .assertWidthIsAtLeast(48.dp)
                .assertHeightIsAtLeast(48.dp)
                .fetchSemanticsNode().boundsInRoot
        }
        bounds.forEachIndexed { index, rect ->
            for (other in index + 1 until bounds.size) {
                assertTrue("${targets[index]} overlaps ${targets[other]}", !rect.overlaps(bounds[other]))
            }
        }
        tabTags.forEach { tag ->
            val layout = labelLayout(tag)
            assertEquals(fontScale, layout.layoutInput.density.fontScale, .001f)
            assertEquals(
                "$tag at ${fontScale}x must allow two lines",
                2,
                layout.layoutInput.maxLines,
            )
            assertEquals(
                "$tag is ellipsized at ${fontScale}x: lines=${layout.lineCount} " +
                    "width=${layout.size.width}",
                false,
                layout.isLineEllipsized(layout.lineCount - 1),
            )
        }
    }

    private fun showBar(fontScale: Float, widthDp: Int = 411) {
        val player = PlayerState(currentBook = TestDataFactory.dataBooks().first())
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density.density, fontScale = fontScale)
            ) {
                AudiobookTheme(darkTheme = false) {
                    Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                        Box(Modifier.requiredWidth(widthDp.dp)) {
                            ListeningDock(joined = true) {
                                MiniPlayerBar(
                                    playerState = player,
                                    onPlayPauseClick = {},
                                    onBarClick = {},
                                    onCloseClick = {},
                                    onRewind = {},
                                )
                                AppBottomBar(selectedTab = SelectedTab.LIBRARY, onSelect = {})
                            }
                        }
                    }
                }
            }
        }
        compose.waitForIdle()
    }

    private fun labelLayout(navTag: String): TextLayoutResult {
        val results = mutableListOf<TextLayoutResult>()
        compose.onNodeWithTag("${navTag}_label", useUnmergedTree = true)
            .fetchSemanticsNode()
            .config[SemanticsActions.GetTextLayoutResult]
            .action
            ?.invoke(results)
        return requireNotNull(results.firstOrNull()) { "the label never reported its layout" }
    }
}
