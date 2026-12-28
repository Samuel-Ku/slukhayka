package com.slukhayka.audiobooks.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.ui.platform.testTag
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import com.slukhayka.audiobooks.data.db.AudiobookEntity
import com.slukhayka.audiobooks.ui.screens.bookDetailPresentation
import com.slukhayka.audiobooks.ui.screens.bookdetail.BookDetailIdentityHeader
import com.slukhayka.audiobooks.ui.theme.AudiobookTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Keep the book identity together and let the rating use the full page width. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "uk-rUA-w411dp-h891dp", sdk = [35])
class BookDetailCompactHeroTest {

    @get:Rule
    val compose = createComposeRule()

    private val book = AudiobookEntity(
        id = "book-detail-f31",
        title = "Трохи ненависті",
        author = "Джо Аберкромбі",
        narrator = "Олександр Завальський",
        description = "Опис",
        coverDrawableRes = 0,
        coverImageUrl = null,
        genre = "Фентезі",
        sourceUrl = "https://4read.org/trohy-nenavysti",
        totalChapters = 15,
        totalDurationSeconds = 3_600,
    )

    private fun showHero(
        narrationAverage: Double? = null,
        narrationVoteCount: Int = 0,
        canRateNarration: Boolean = false,
        ownNarrationRating: Int? = null,
        width: Int? = null,
        withControls: Boolean = false,
        fontScale: Float = 1f,
    ) {
        val presentation = bookDetailPresentation(book, emptyList(), emptyList())
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density.density, fontScale = fontScale)
            ) {
                AudiobookTheme(darkTheme = true) {
                    Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                        Box(
                            // `width()` under Surface(fillMaxSize) keeps the
                            // parent's MIN constraint (411 dp) and silently
                            // stays 411 — the «360 dp» test was measuring 411.
                            // `requiredWidth` forces the exact viewport.
                            modifier = if (width != null) {
                                Modifier.requiredWidth(width.dp).fillMaxHeight()
                            } else {
                                Modifier.fillMaxSize()
                            }
                        ) {
                            BookDetailIdentityHeader(
                                book = book,
                                presentation = presentation,
                                narrationAverage = narrationAverage,
                                narrationVoteCount = narrationVoteCount,
                                canRateNarration = canRateNarration,
                                ownNarrationRating = ownNarrationRating,
                                playbackActions = if (withControls) {
                                    { Box(Modifier.fillMaxWidth().height(56.dp).testTag("test_controls")) }
                                } else null,
                            )
                        }
                    }
                }
            }
        }
        compose.waitForIdle()
    }

    @Test
    fun `the phone pairs the cover with the title and author`() {
        showHero()
        val cover = compose.onNodeWithTag("book_detail_cover_art").fetchSemanticsNode().boundsInRoot
        val title = compose.onNodeWithTag("book_detail_title", useUnmergedTree = true)
            .fetchSemanticsNode().boundsInRoot
        val page = compose.onNodeWithTag("book_detail_cover").fetchSemanticsNode().boundsInRoot
        assertEquals("cover ratio", cover.width * 1.5f, cover.height, 1f)
        assertTrue("artwork starts inside the page", cover.left > page.left)
        val author = compose.onNodeWithTag("book_detail_author_link", useUnmergedTree = true)
            .fetchSemanticsNode().boundsInRoot
        assertEquals("title and author share the leading edge", author.left, title.left, 1f)
        assertEquals("column gutter", with(compose.density) { 16.dp.toPx() }, title.left - cover.right, 1f)
        assertTrue("the title shares the artwork row", title.top < cover.bottom)
        assertTrue("leave room for the title", cover.width < page.width * .35f)
    }

    @Test
    fun `the narrator follows the genre and stars touch their own names`() {
        showHero(width = 411, canRateNarration = true)
        fun bounds(tag: String) = compose.onNodeWithTag(tag, useUnmergedTree = true)
            .fetchSemanticsNode().boundsInRoot
        val genre = bounds("book_detail_metadata_chips")
        val author = bounds("book_detail_author_link")
        val narrator = bounds("book_detail_narrator_link")
        assertTrue("genre follows author", genre.top >= author.bottom)
        assertTrue("narrator follows genre", narrator.top >= genre.bottom)
        assertTrue("rating clears the entire identity", bounds("narration_rating_row").top >= narrator.bottom)
        for (role in listOf("author", "narrator")) {
            val name = bounds("book_detail_${role}_link")
            val bookmark = bounds("book_detail_${role}_bookmark")
            assertEquals("no gap to the favourite target", name.right, bookmark.left, 1f)
            assertEquals("same row", name.center.y, bookmark.center.y, 1f)
            assertTrue("a full touch target", bookmark.width >= with(compose.density) { 48.dp.toPx() } - 1f)
        }
    }

    @Test
    fun `compact vertical spacing keeps every star reachable at phone font scale`() {
        showHero(width = 411, fontScale = 1.15f, canRateNarration = true, withControls = true)
        fun bounds(tag: String) = compose.onNodeWithTag(tag, useUnmergedTree = true)
            .fetchSemanticsNode().boundsInRoot
        val page = bounds("book_detail_cover")
        val cover = bounds("book_detail_cover_art")
        val title = bounds("book_detail_title")
        val facts = bounds("book_detail_playback_edition")
        val actions = bounds("test_controls")
        val stars = bounds("narration_rating_own_stars")
        with(compose.density) {
            assertEquals("top inset", 8.dp.toPx(), minOf(cover.top, title.top) - page.top, 2f)
            assertEquals("action gap", 12.dp.toPx(), actions.top - maxOf(cover.bottom, facts.bottom), 2f)
            assertTrue("rating directly follows controls", stars.top - actions.bottom <= 6.dp.toPx() + 1f)
            assertTrue("no overlap", actions.bottom <= stars.top)
        }
        assertStarGeometry()
    }

    @Test
    fun `the chapter chip carries the count once`() {
        showHero()
        compose.onNodeWithText("15 15 розділів", substring = true).assertDoesNotExist()
        compose.onNodeWithText("15 розділів", substring = true).assertExists()
    }

    @Test
    fun `the narration rating uses the page at 360 dp and two hundred percent text`() {
        showHero(
            narrationAverage = 4.6,
            narrationVoteCount = 128,
            canRateNarration = true,
            width = 360,
            fontScale = 2f,
        )
        val row = compose.onNodeWithTag("narration_rating_row").fetchSemanticsNode().boundsInRoot
        val average = compose.onNodeWithTag("narration_rating_average", useUnmergedTree = true)
            .fetchSemanticsNode().boundsInRoot
        val root = compose.onNodeWithTag("book_detail_cover").fetchSemanticsNode().boundsInRoot
        val cover = compose.onNodeWithTag("book_detail_cover_art").fetchSemanticsNode().boundsInRoot
        assertTrue(
            "the rating row must stay inside the page: row.right=${row.right} page.right=${root.right}",
            row.right <= root.right + 1f,
        )
        assertTrue(
            "the average label must stay inside the rating row: average.right=${average.right} row.right=${row.right}",
            average.right <= row.right + 1f,
        )
        assertTrue("rating clears the cover", row.top >= cover.bottom)
        assertEquals("rating has both page margins", root.center.x, row.center.x, 1f)
        assertTrue("the whole scale fits", row.width >= with(compose.density) { 150.dp.toPx() } - 1f)
    }

    @Test
    fun `the rating follows the editorial identity on phones`() {
        showHero(narrationAverage = 4.6, narrationVoteCount = 12, canRateNarration = true, width = 411)
        val row = compose.onNodeWithTag("narration_rating_row").fetchSemanticsNode().boundsInRoot
        val title = compose.onNodeWithTag("book_detail_title", useUnmergedTree = true)
            .fetchSemanticsNode().boundsInRoot
        val average = compose.onNodeWithTag("narration_rating_average", useUnmergedTree = true)
            .fetchSemanticsNode().boundsInRoot
        assertTrue("rating follows title", row.top >= title.bottom)
        assertTrue("average remains inside row", average.left >= row.left && average.right <= row.right)
    }

    @Test
    fun `all five interactive stars stay on the page at 360 dp and two hundred percent text`() {
        showHero(
            narrationAverage = 4.6,
            narrationVoteCount = 128,
            canRateNarration = true,
            ownNarrationRating = 4,
            width = 360,
            fontScale = 2f,
        )
        val page = compose.onNodeWithTag("book_detail_cover").fetchSemanticsNode().boundsInRoot
        val cover = compose.onNodeWithTag("book_detail_cover_art").fetchSemanticsNode().boundsInRoot
        val star1 = compose.onNodeWithTag("rating_star_1").fetchSemanticsNode().boundsInRoot
        val star5 = compose.onNodeWithTag("rating_star_5").fetchSemanticsNode().boundsInRoot
        compose.onNodeWithTag("rating_star_5").assertIsDisplayed()
        assertTrue(
            "the fifth star must stay inside the page: star5.right=${star5.right} page.right=${page.right}",
            star5.right <= page.right + 1f,
        )
        assertTrue("rating is below the cover", star1.top >= cover.bottom)
        assertStarGeometry()
    }

    private fun assertStarGeometry() {
        val scale = compose.onNodeWithTag("narration_rating_own_stars").fetchSemanticsNode().boundsInRoot
        assertEquals("one adjustable target", with(compose.density) { 48.dp.toPx() }, scale.height, 1f)
        val step = with(compose.density) { 30.dp.toPx() }
        val icons = (1..5).map { position ->
            val icon = compose.onNodeWithTag("rating_star_$position").assertIsDisplayed()
                .fetchSemanticsNode().boundsInRoot
            assertEquals("visible glyph width", step, icon.width, 1f)
            assertTrue("each icon is inside the scale", scale.left <= icon.left && icon.right <= scale.right)
            icon
        }
        icons.zipWithNext().forEach { (left, right) ->
            assertEquals("one line", left.top, right.top, 1f)
            assertEquals("no gap between icon boxes", left.right, right.left, 1f)
            assertEquals("compact visual step", step, right.center.x - left.center.x, 1f)
        }
    }

    @Test
    fun `a narrow phone keeps five stars together even before the first vote`() {
        showHero(canRateNarration = true, width = 320)
        assertStarGeometry()
    }

    @Test
    fun `an own rating state still renders all five interactive stars`() {
        showHero(
            narrationAverage = 4.6,
            narrationVoteCount = 12,
            canRateNarration = true,
            ownNarrationRating = 4,
            width = 411,
        )
        assertStarGeometry()
    }

}
