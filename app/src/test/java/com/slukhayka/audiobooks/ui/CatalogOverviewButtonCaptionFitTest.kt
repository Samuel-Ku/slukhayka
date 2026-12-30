package com.slukhayka.audiobooks.ui

import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.slukhayka.audiobooks.R
import com.slukhayka.audiobooks.ui.screens.CatalogOverviewModeBar
import com.slukhayka.audiobooks.ui.theme.PaperInkTheme
import com.slukhayka.audiobooks.ui.theme.PaperInkType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = android.app.Application::class, sdk = [36], qualifiers = "pl-rPL-w411dp-h891dp")
class CatalogOverviewButtonCaptionFitTest {
    @get:Rule val compose = createComposeRule()

    @Test fun polishPhoneKeepsWholeModeCaptionsAndTenThousandOnOneLine() = assertFit(411.dp, 1f)

    @Test
    @Config(qualifiers = "pl-rPL-w320dp-h891dp")
    fun polishNarrowPhoneKeepsWholeModeCaptionsAtLargerText() = assertFit(320.dp, 1.3f)

    @Test
    @Config(qualifiers = "pl-rPL-w320dp-h891dp")
    fun polishAccessibleTextKeepsFullCounterAndAccessibleModeName() = assertFit(320.dp, 2f)

    private fun assertFit(width: Dp, fontScale: Float) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val catalogCaption = context.getString(R.string.catalog1826_all_books_count, 10000)
        val collectionsCaption = context.getString(R.string.catalog1826_collections)
        assertEquals("The fixture must exercise the observed Polish caption", "Wszystkie książki · 10000", catalogCaption)
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale)) {
                PaperInkTheme {
                    Box(Modifier.width(width)) {
                        CatalogOverviewModeBar(catalog = true, workCount = 10000, onSelect = {})
                    }
                }
            }
        }
        assertCaption("overview_mode_collections", collectionsCaption, requireCounter = false)
        assertCaption("overview_mode_catalog", catalogCaption, requireCounter = true)
    }

    private fun assertCaption(tag: String, accessibleCaption: String, requireCounter: Boolean) {
        compose.onNodeWithTag(tag).assertIsDisplayed()
            .assert(hasText(accessibleCaption) or hasContentDescription(accessibleCaption))
        val layouts = mutableListOf<TextLayoutResult>()
        val captionNode = compose.onNode(
            SemanticsMatcher.keyIsDefined(SemanticsActions.GetTextLayoutResult) and hasAnyAncestor(hasTestTag(tag)),
            useUnmergedTree = true,
        )
        captionNode.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        val layout = layouts.single()
        val diagnostic = "$tag lines=${layout.lineCount}, overflow=${layout.hasVisualOverflow}, widthOverflow=${layout.didOverflowWidth}, heightOverflow=${layout.didOverflowHeight}, paragraphWidth=${layout.multiParagraph.width}, paragraphHeight=${layout.multiParagraph.height}, exceededLines=${layout.multiParagraph.didExceedMaxLines}, lineLeft=${layout.getLineLeft(0)}, lineRight=${layout.getLineRight(0)}, size=${layout.size}, constraints=${layout.layoutInput.constraints}, lineBottom=${layout.getLineBottom(0)}, text=${layout.layoutInput.text}"
        val visibleBounds = captionNode.fetchSemanticsNode().boundsInRoot
        assertTrue("$diagnostic, visibleBounds=$visibleBounds", layout.size.width <= visibleBounds.width + 1f)
        assertTrue("$diagnostic, visibleBounds=$visibleBounds", layout.size.height <= visibleBounds.height + 1f)
        assertEquals(diagnostic, 1, layout.lineCount)
        assertTrue(diagnostic, layout.getLineLeft(0) >= -1f)
        assertTrue(diagnostic, layout.getLineRight(0) <= visibleBounds.width + 1f)
        assertTrue(diagnostic, layout.getLineBottom(0) <= visibleBounds.height + 1f)
        assertFalse(diagnostic, layout.isLineEllipsized(0))
        assertEquals("Use the full-size mode tab caption", PaperInkType.BodyStrong.fontSize.value,
            layout.layoutInput.style.fontSize.value, 0.01f)
        if (requireCounter) {
            val rendered = layout.layoutInput.text.text
            val counterEnd = rendered.indexOf("10000") + "10000".length
            assertTrue("The actual visible caption must retain the whole number: $rendered", rendered.contains("10000"))
            assertTrue("The number must stay inside the visible line", layout.getLineEnd(0, visibleEnd = true) >= counterEnd)
        }
    }
}
