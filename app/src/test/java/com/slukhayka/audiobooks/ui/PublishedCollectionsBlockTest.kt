package com.slukhayka.audiobooks.ui

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.slukhayka.audiobooks.R
import com.slukhayka.audiobooks.ui.screens.collections.PublishedCollectionRow
import com.slukhayka.audiobooks.ui.screens.collections.PublishedCollectionsBlock
import com.slukhayka.audiobooks.ui.theme.AudiobookTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Spec-51 (#691) — the published block exists only when there is something to show.
 *
 * spec-46 T14 (колекційний зріз): the heading and the row meta line are
 * resources now, so the locale is explicit instead of inherited from the host.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class, qualifiers = "uk-rUA", sdk = [36])
class PublishedCollectionsBlockTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    private fun setBlock(
        rows: List<PublishedCollectionRow>,
        onOpen: (String) -> Unit = {},
        onRenamePseudonym: (() -> Unit)? = null
    ) {
        composeTestRule.setContent {
            AudiobookTheme(darkTheme = true) {
                PublishedCollectionsBlock(
                    rows = rows,
                    onOpen = onOpen,
                    onRenamePseudonym = onRenamePseudonym
                )
            }
        }
    }

    /**
     * Spec-51 (#691) — the public name is changeable, and the action belongs to
     * the BLOCK rather than to a row: one pseudonym covers every collection, and
     * a per-row action would suggest otherwise.
     */
    @Test
    fun `the public name is changeable once, for the whole block`() {
        var renames = 0
        setBlock(
            rows = listOf(
                PublishedCollectionRow("doc-1", "Магія", 3, "Слухач"),
                PublishedCollectionRow("doc-2", "Космос", 1, "Слухач")
            ),
            onRenamePseudonym = { renames++ }
        )

        composeTestRule.onNodeWithTag("published_rename_pseudonym").assertIsDisplayed()
        composeTestRule.onNodeWithTag("published_rename_pseudonym").performClick()
        assertEquals(1, renames)
    }

    @Test
    fun `without the rename seam there is no dead action on the block`() {
        // A caller that cannot rename must not be shown a button that does
        // nothing — the same rule as everywhere else on these surfaces.
        setBlock(rows = listOf(PublishedCollectionRow("doc-1", "Магія", 3, "Слухач")))

        composeTestRule.onNodeWithTag("published_rename_pseudonym").assertDoesNotExist()
    }

    @Test
    fun `nothing is rendered when nothing is published`() {
        setBlock(emptyList())
        composeTestRule.onNodeWithTag("published_collections_block").assertDoesNotExist()
    }

    @Test
    fun `published rows show the title, count and pseudonym, and open by document id`() {
        var opened: String? = null
        setBlock(
            rows = listOf(
                PublishedCollectionRow("doc-1", "Магія", 3, "Слухач"),
                PublishedCollectionRow("doc-2", "Космос", 1, "Слухач")
            ),
            onOpen = { opened = it }
        )

        composeTestRule.onNodeWithTag("published_collections_block").assertIsDisplayed()
        composeTestRule.onNodeWithText("Магія").assertIsDisplayed()
        // UK few: «3 книги · Слухач» — the count reuses the shared book plural.
        composeTestRule
            .onNodeWithText(
                context.resources.getQuantityString(R.plurals.book_count, 3, 3) + " · Слухач"
            )
            .assertIsDisplayed()

        composeTestRule.onNodeWithTag("published_collection_row_doc-2").performClick()
        assertEquals("doc-2", opened)
    }
    @Test
    fun `a hidden collection shows the community verdict`() {
        setBlock(rows = listOf(PublishedCollectionRow("doc-1", "Магія", 3, "Слухач", hidden = true)))

        composeTestRule.onNodeWithText("Приховано за скаргами").assertIsDisplayed()
    }

    @Test
    fun `a rated collection shows its real average and vote count`() {
        setBlock(
            rows = listOf(
                PublishedCollectionRow(
                    "doc-1",
                    "Магія",
                    3,
                    "Слухач",
                    average = 4.5,
                    ratingCount = 2
                )
            )
        )

        composeTestRule.onNodeWithText("4.5 · 2 оцінки").assertIsDisplayed()
    }

    @Test
    fun `an unrated collection shows the honest empty line, never stars`() {
        setBlock(rows = listOf(PublishedCollectionRow("doc-1", "Магія", 3, "Слухач")))

        composeTestRule.onNodeWithText("Ще без оцінок").assertIsDisplayed()
        composeTestRule.onNodeWithText("0.0 · 0 оцінок").assertDoesNotExist()
    }
}
