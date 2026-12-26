package com.slukhayka.audiobooks.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.slukhayka.audiobooks.ui.theme.AudiobookTheme
import com.slukhayka.audiobooks.ui.theme.PaperInkType
import com.slukhayka.audiobooks.ui.theme.paperInkDarkScheme
import com.slukhayka.audiobooks.ui.theme.paperInkLightScheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * F10 of the 2026-10-28 device audit, continued past the settings subtree —
 * the pushed catalogue index screens were the last legacy `TopAppBar` next to
 * a «Папір і голос» root.
 *
 * The contract every index screen inherits from [IndexScreenScaffold]: the
 * paper/ink scheme of the app, an adaptive title with a visible 48 dp back button, the honest count riding the header as its
 * subtitle, a heading that takes entry focus, and the #1235 narrow-pane
 * geometry.
 */
@RunWith(RobolectricTestRunner::class)
// NATIVE graphics: without it Robolectric's text metrics are degenerate (a
// whole title measured 24 px wide), so a clipping assertion would be a lie in
// either direction.
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "uk-rUA-w411dp-h891dp")
class IndexScreenScaffoldTest {

    @get:Rule
    val compose = createComposeRule()

    @Test
    fun `a pushed index screen follows the paper scheme of a light app`() {
        assertEquals(paperInkLightScheme().background, contentBackground(darkOuterTheme = false))
    }

    @Test
    fun `a pushed index screen follows the ink scheme of a dark app`() {
        assertEquals(paperInkDarkScheme().background, contentBackground(darkOuterTheme = true))
    }

    @Test
    fun `the paper header names the screen and carries the count as its subtitle`() {
        showScaffold(darkOuterTheme = false, subtitle = "4 серії", width = 411)
        compose.onNodeWithTag("secondary_screen_heading")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Heading, Unit))
            .assertIsFocused()
        compose.onNodeWithTag("secondary_screen_subtitle")
            .assertIsDisplayed()
            .assertTextEquals("4 серії")
        // The back control is the same 48 dp target with its Ukrainian name.
        compose.onNodeWithContentDescription("Назад")
            .assertHeightIsAtLeast(48.dp)
    }

    @Test
    fun `the expanded index uses the screen title`() {
        val layout = layoutOf(title = "Серії", fontScale = 1f, width = 411)
        assertEquals(PaperInkType.ScreenTitle.fontSize, layout.layoutInput.style.fontSize)
        assertEquals(PaperInkType.ScreenTitle.fontFamily, layout.layoutInput.style.fontFamily)
        assertEquals(PaperInkType.ScreenTitle.fontWeight, layout.layoutInput.style.fontWeight)
    }

    @Test
    fun `the subtitle rides under the title, above the body`() {
        showScaffold(darkOuterTheme = false, subtitle = "4 серії", width = 411)
        val title = compose.onNodeWithTag("secondary_screen_heading", useUnmergedTree = true)
            .getUnclippedBoundsInRoot()
        val subtitle = compose.onNodeWithTag("secondary_screen_subtitle", useUnmergedTree = true)
            .getUnclippedBoundsInRoot()
        val body = compose.onNodeWithTag("index_body", useUnmergedTree = true)
            .getUnclippedBoundsInRoot()
        assertTrue(
            "the subtitle must sit under the title: title.bottom=${title.bottom} " +
                "subtitle.top=${subtitle.top}",
            subtitle.top.value >= title.bottom.value - 1f
        )
        assertTrue(
            "the subtitle must stay part of the header, not a body row: " +
                "subtitle.bottom=${subtitle.bottom} body.top=${body.top}",
            subtitle.bottom.value <= body.top.value + 1f
        )
    }

    @Test
    fun `a long title is not clipped at 320 dp at two hundred percent text`() {
        val layout = layoutOf(title = "Рейтинг медіатеки", fontScale = 2f, width = 320)
        assertEquals(PaperInkType.SectionTitle.fontSize, layout.layoutInput.style.fontSize)
        assertEquals(PaperInkType.SectionTitle.fontFamily, layout.layoutInput.style.fontFamily)
        assertEquals(PaperInkType.SectionTitle.fontWeight, layout.layoutInput.style.fontWeight)
        assertEquals(3, layout.layoutInput.maxLines)
        assertTrue(
            "the header must grow to hold the title, lines=${layout.lineCount}",
            layout.lineCount <= 3
        )
        assertEquals(
            "the title must not ellipsize at 320 dp / 200 %: width=${layout.size.width}",
            false,
            layout.isLineEllipsized(layout.lineCount - 1)
        )
    }

    @Test
    fun `the narrow list pane keeps back and actions on their own row and the title full width`() {
        compose.setContent {
            AudiobookTheme(darkTheme = false) {
                Box(Modifier.width(208.dp).fillMaxHeight()) {
                    IndexScreenScaffold(
                        title = "Олександр Довженко-Петренко",
                        onBackClick = {},
                        subtitle = "3 книги",
                        actions = {
                            Box(
                                Modifier
                                    .size(48.dp)
                                    .testTag("index_header_action")
                            )
                        },
                    ) { innerPadding ->
                        Text(text = "body", modifier = Modifier.padding(innerPadding))
                    }
                }
            }
        }
        compose.waitForIdle()

        val paneWidth = 208f
        val title = compose.onNodeWithTag("secondary_screen_heading", useUnmergedTree = true)
            .assertIsDisplayed()
            .getUnclippedBoundsInRoot()
        val back = compose.onNodeWithTag("secondary_screen_back", useUnmergedTree = true)
            .assertIsDisplayed()
            .getUnclippedBoundsInRoot()
        val action = compose.onNodeWithTag("index_header_action", useUnmergedTree = true)
            .assertIsDisplayed()
            .getUnclippedBoundsInRoot()
        val subtitle = compose.onNodeWithTag("secondary_screen_subtitle", useUnmergedTree = true)
            .assertIsDisplayed()
            .getUnclippedBoundsInRoot()

        assertEquals(
            "the back and the action share their own row: back=${back.centerY()} " +
                "action=${action.centerY()}",
            back.centerY(),
            action.centerY(),
            1f
        )
        assertTrue(
            "the title starts below the navigation row: title.top=${title.top} " +
                "back.bottom=${back.bottom}",
            title.top.value >= back.bottom.value - 1f
        )
        assertTrue(
            "the title keeps the pane's width at 208 dp, was ${title.width()} dp",
            title.width() >= paneWidth - 2 * 20f - 1f
        )
        assertTrue(
            "the subtitle stays under the title: title.bottom=${title.bottom} " +
                "subtitle.top=${subtitle.top}",
            subtitle.top.value >= title.bottom.value - 1f
        )
        // Entry focus and the count contract are unchanged by the geometry.
        compose.onNodeWithTag("secondary_screen_heading", useUnmergedTree = true)
            .assertIsFocused()
    }

    private fun layoutOf(
        title: String,
        fontScale: Float,
        width: Int,
    ): TextLayoutResult {
        showScaffold(
            darkOuterTheme = false,
            subtitle = "4 серії",
            width = width,
            title = title,
            fontScale = fontScale
        )
        val results = mutableListOf<TextLayoutResult>()
        compose.onNodeWithTag("secondary_screen_heading", useUnmergedTree = true)
            .fetchSemanticsNode()
            .config[SemanticsActions.GetTextLayoutResult]
            .action
            ?.invoke(results)
        return requireNotNull(results.firstOrNull()) { "the heading never reported its layout" }
    }

    private fun contentBackground(darkOuterTheme: Boolean): Color {
        var background: Color? = null
        compose.setContent {
            AudiobookTheme(darkTheme = darkOuterTheme) {
                IndexScreenScaffold(
                    title = "Серії",
                    onBackClick = {},
                    subtitle = "4 серії",
                ) { innerPadding ->
                    background = MaterialTheme.colorScheme.background
                    Text(text = "body", modifier = Modifier.padding(innerPadding))
                }
            }
        }
        compose.waitForIdle()
        return requireNotNull(background) { "the index body never composed" }
    }

    private fun showScaffold(
        darkOuterTheme: Boolean,
        subtitle: String,
        width: Int,
        title: String = "Серії",
        fontScale: Float = 1f,
    ) {
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density.density, fontScale = fontScale)
            ) {
                AudiobookTheme(darkTheme = darkOuterTheme) {
                    Box(Modifier.width(width.dp).fillMaxHeight()) {
                        IndexScreenScaffold(
                            title = title,
                            onBackClick = {},
                            subtitle = subtitle,
                        ) { innerPadding ->
                            Text(
                                text = "body",
                                modifier = Modifier
                                    .padding(innerPadding)
                                    .testTag("index_body")
                            )
                        }
                    }
                }
            }
        }
        compose.waitForIdle()
    }

    private fun androidx.compose.ui.unit.DpRect.width(): Float = right.value - left.value

    private fun androidx.compose.ui.unit.DpRect.centerY(): Float =
        (top.value + bottom.value) / 2f
}
