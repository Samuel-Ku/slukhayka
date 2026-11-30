package com.slukhayka.audiobooks.ui.snapshots

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import com.github.takahirom.roborazzi.RobolectricDeviceQualifiers
import com.slukhayka.audiobooks.ui.components.RootSearchField
import com.slukhayka.audiobooks.ui.theme.AudiobookTheme
import com.slukhayka.audiobooks.ui.theme.PaperInkDimens
import com.slukhayka.audiobooks.ui.theme.PaperInkTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * The two roots' search rows are the SAME row (CONTEXT.md «Search Field on
 * Roots», #1874): «Огляд» (paper theme) and the still-legacy «Медіатека» both
 * compose [RootSearchField], so their measured height and corner radius must
 * come from the shared tokens — not from two local literals that can drift.
 *
 * This is a visible-behaviour measurement: the height is read from the layout
 * bounds of the field itself, and the radius from the rendered pixels — the
 * root view is drawn to a bitmap on a white ground and the first row of the
 * field's left edge is where the straight border starts, i.e. the corner
 * radius. It reads the tokens rather than restating 52/16, so a future token
 * change moves both roots and this test together.
 *
 * Both roots are composed side by side in one test composition: the Медіатека
 * row really is rendered under the legacy theme it ships in, while «Огляд»
 * stays under paper — the equality claim covers the two-theme case, not two
 * copies of the same theme.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "uk-rUA-" + RobolectricDeviceQualifiers.Pixel8, sdk = [36])
class SearchFieldMeasurementTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    /** The live composition's view, captured so a test can draw it to a bitmap. */
    private lateinit var rootView: View

    private val scopes = listOf(
        Scope(
            name = "Огляд",
            paper = true,
            hint = "Пошук книги або автора",
            label = "Пошук книги або автора",
            clearDescription = "Очистити пошук",
            inputTag = "home_search_input",
            surfaceTag = "home_search_surface",
            clearTag = "home_search_clear",
        ),
        Scope(
            name = "Медіатека",
            paper = false,
            hint = "Мої книги",
            label = "Пошук у медіатеці",
            clearDescription = "Очистити пошук у медіатеці",
            inputTag = "library_search",
            surfaceTag = "library_search_zone",
            clearTag = "library_search_clear",
        ),
    )

    @Test
    fun both_roots_draw_the_shared_fifty_two_dp_row() {
        renderBoth()
        val expected = PaperInkDimens.SearchFieldHeight

        scopes.forEach { scope ->
            val bounds = composeTestRule.onNodeWithTag(scope.surfaceTag)
                .getUnclippedBoundsInRoot()

            assertEquals(
                "${scope.name} search row is ${bounds.height}; the shared token is $expected",
                expected.value,
                bounds.height.value,
                0.5f,
            )
        }
    }

    @Test
    fun both_roots_draw_the_shared_corner_radius() {
        renderBoth()
        val expectedPx = with(composeTestRule.density) {
            PaperInkDimens.SearchFieldRadius.toPx()
        }

        val bitmap = composeTestRule.runOnIdle { drawRootView() }
        scopes.forEach { scope ->
            val node = composeTestRule.onNodeWithTag(scope.surfaceTag).fetchSemanticsNode()
            val measured = measureCornerRadiusPx(bitmap, node)
            assertTrue(
                "${scope.name} corner radius is ${"%.1f".format(measured)}px, expected ~" +
                    "${"%.1f".format(expectedPx)}px (${PaperInkDimens.SearchFieldRadius}); " +
                    "the rounded corner is clipped to a radius, not a square",
                abs(measured - expectedPx) <= 2f * composeTestRule.density.density,
            )
        }
    }

    /** The ✕ keeps the canonical 48 dp target on both roots, not a 40 dp one. */
    @Test
    fun both_roots_give_the_clear_control_a_forty_eight_dp_target() {
        renderBoth(query = "Гібсон")

        scopes.forEach { scope ->
            composeTestRule.onNodeWithTag(scope.clearTag).assertIsDisplayed()
            val bounds = composeTestRule.onNodeWithTag(scope.clearTag)
                .getUnclippedBoundsInRoot()
            assertEquals(
                "${scope.name} ✕ is ${bounds.width} dp — the shared target is " +
                    PaperInkDimens.TouchTarget,
                PaperInkDimens.TouchTarget.value,
                bounds.width.value,
                0.5f,
            )
        }
    }

    private fun renderBoth(query: String = "") {
        composeTestRule.setContent {
            rootView = LocalView.current
            val current = remember { mutableStateOf(query) }
            Column {
                scopes.forEach { scope ->
                    val content: @Composable () -> Unit = {
                        Box(modifier = Modifier.background(Color.White)) {
                            RootSearchField(
                                query = current.value,
                                onQueryChange = { current.value = it },
                                hint = scope.hint,
                                label = scope.label,
                                clearContentDescription = scope.clearDescription,
                                inputTag = scope.inputTag,
                                surfaceTag = scope.surfaceTag,
                                clearTag = scope.clearTag,
                                modifier = Modifier.width(360.dp),
                            )
                        }
                    }
                    if (scope.paper) {
                        PaperInkTheme(darkTheme = false) { content() }
                    } else {
                        AudiobookTheme(darkTheme = false) { content() }
                    }
                }
            }
        }
        composeTestRule.waitForIdle()
    }

    /** Draw the live composition's view on the test thread; no async frame is needed. */
    private fun drawRootView(): Bitmap {
        val bitmap = Bitmap.createBitmap(rootView.width, rootView.height, Bitmap.Config.ARGB_8888)
        rootView.draw(Canvas(bitmap))
        return bitmap
    }

    /**
     * Fit a circle to the rendered top-left corner.
     *
     * A rounded rectangle with radius R has its corner arc on a circle centred
     * at (R, R): for each row y inside the corner the first inked pixel sits at
     * `x(y) = R - sqrt(R² - (R - y)²)`. Sampling that boundary on a real render
     * and picking the R whose arc passes closest to every point measures the
     * radius the pixels show. The outer edge of the 1 dp border is ~1 px
     * outside the clip, hence the 2 dp tolerance.
     */
    private fun measureCornerRadiusPx(bitmap: Bitmap, node: androidx.compose.ui.semantics.SemanticsNode): Float {
        val left = node.boundsInRoot.left.roundToInt()
        val top = node.boundsInRoot.top.roundToInt()
        val widthPx = node.boundsInRoot.width.roundToInt()
        val ground = bitmap.getPixel(left, top)

        val boundary = (2..40).mapNotNull { y ->
            val x = (0 until widthPx / 2).firstOrNull { dx ->
                differs(bitmap.getPixel(left + dx, top + y), ground)
            } ?: return@mapNotNull null
            if (x <= 0) null else y.toFloat() to x.toFloat()
        }
        if (boundary.isEmpty()) error("no corner arc found")

        var bestRadius = 0f
        var bestError = Float.MAX_VALUE
        var candidate = 20f
        while (candidate <= 70f) {
            // The border stroke is ~1 px outside the clip; the sample rows sit
            // at pixel centres, so y is offset by half a pixel.
            val error = boundary.sumOf { (y, x) ->
                val dy = candidate - (y + 0.5f)
                val model = candidate - kotlin.math.sqrt((candidate * candidate - dy * dy).coerceAtLeast(0f))
                abs(model - x).toDouble()
            }
            if (error < bestError) {
                bestError = error.toFloat()
                bestRadius = candidate
            }
            candidate += 0.25f
        }
        return bestRadius
    }

    private fun differs(a: Int, b: Int): Boolean {
        val distance = abs(android.graphics.Color.red(a) - android.graphics.Color.red(b)) +
            abs(android.graphics.Color.green(a) - android.graphics.Color.green(b)) +
            abs(android.graphics.Color.blue(a) - android.graphics.Color.blue(b)) +
            abs(android.graphics.Color.alpha(a) - android.graphics.Color.alpha(b))
        return distance > 26
    }

    private data class Scope(
        val name: String,
        val paper: Boolean,
        val hint: String,
        val label: String,
        val clearDescription: String,
        val inputTag: String,
        val surfaceTag: String,
        val clearTag: String,
    )
}
