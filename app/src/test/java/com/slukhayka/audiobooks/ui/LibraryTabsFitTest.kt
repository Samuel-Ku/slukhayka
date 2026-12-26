package com.slukhayka.audiobooks.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.slukhayka.audiobooks.ui.screens.LibrarySectionTabs
import com.slukhayka.audiobooks.ui.theme.AudiobookTheme
import com.slukhayka.audiobooks.ui.theme.PaperInkThemedContent
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The Saved section keeps a full-width switcher at every scale. */
abstract class LibraryTabsFitTestBase {

    @get:Rule
    val composeTestRule = createComposeRule()

    /** The three tab labels in the test's locale. */
    protected abstract val labels: List<String>

    private fun setBand(fontScale: Float) {
        composeTestRule.setContent {
            val current = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density = current.density, fontScale = fontScale)
            ) {
                AudiobookTheme(darkTheme = true) {
                    PaperInkThemedContent {
                        Box(modifier = Modifier.width(411.dp)) {
                            LibrarySectionTabs(
                                booksSelected = false,
                                savedSelected = true,
                                onBooks = {},
                                onShelves = {},
                                onSaved = {},
                                tabLabelMaxLines = 2
                            )
                        }
                    }
                }
            }
        }
    }

    protected fun assertNoEllipsis(fontScale: Float) {
        setBand(fontScale)
        for (label in labels) {
            val layouts = mutableListOf<TextLayoutResult>()
            composeTestRule
                .onNodeWithText(label, useUnmergedTree = true)
                .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
            val layout = layouts.single()
            val ellipsized = (0 until layout.lineCount).firstOrNull { layout.isLineEllipsized(it) }
            assertFalse(
                "таб «$label» еліпситься на 411 dp при fontScale $fontScale " +
                    "(line=$ellipsized of ${layout.lineCount}, size=${layout.size}, " +
                    "constraints=${layout.layoutInput.constraints})",
                ellipsized != null
            )
        }
    }

    protected fun tabWidthDp() = composeTestRule
        .onNodeWithTag("library_tab_books", useUnmergedTree = true)
        .getUnclippedBoundsInRoot()
        .let { it.right - it.left }

    @Test
    fun `411 dp keeps every tab whole at fontScale 1_0 across the row`() {
        assertNoEllipsis(fontScale = 1.0f)
        assertTrue(
            "the section tabs should each use a third of the available width, got ${tabWidthDp()}",
            tabWidthDp() in 120.dp..130.dp
        )
    }

    @Test
    fun `411 dp keeps every tab whole at fontScale 1_15`() {
        assertNoEllipsis(fontScale = 1.15f)
    }

    @Test
    fun `411 dp keeps every tab whole at fontScale 1_5`() {
        assertNoEllipsis(fontScale = 1.5f)
    }

    @Test
    fun `411 dp keeps every tab whole at fontScale 2_0`() {
        assertNoEllipsis(fontScale = 2.0f)
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "uk-rUA-w411dp-h891dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LibraryTabsFitTest : LibraryTabsFitTestBase() {
    override val labels = listOf("Книги", "Полиці", "Збережене")

    /** A longer translation must keep its share of the row. */
    @Test
    fun `uk at fontScale 1_15 uses full width`() {
        assertNoEllipsis(fontScale = 1.15f)
        assertTrue(
            "the switcher must give the tabs the full width, got ${tabWidthDp()}",
            tabWidthDp() > 120.dp
        )
    }
}

