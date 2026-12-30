package com.slukhayka.audiobooks.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import com.slukhayka.audiobooks.data.achievements.ShowcaseAwardSnapshot
import com.slukhayka.audiobooks.ui.screens.collections.CollectionWithBookRow
import com.slukhayka.audiobooks.ui.screens.collections.CuratorProfileContent
import com.slukhayka.audiobooks.ui.screens.collections.PublicCollectionsRail
import com.slukhayka.audiobooks.ui.theme.AudiobookTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import kotlin.math.abs
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Spec-51 (#693) — the rail and the curator profile are honest shelves. */
@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class, sdk = [36])
class PublicCollectionsRailTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private val rated = CollectionWithBookRow(
        documentId = "doc-1",
        authorId = "author-1",
        title = "Магія",
        pseudonym = "Слухач",
        average = 4.5,
        ratingCount = 2
    )

    private fun setRail(
        rows: List<CollectionWithBookRow>,
        onOpen: (String) -> Unit = {},
        onOpenCurator: (String) -> Unit = {}
    ) {
        composeTestRule.setContent {
            AudiobookTheme(darkTheme = true) {
                PublicCollectionsRail(rows = rows, onOpen = onOpen, onOpenCurator = onOpenCurator)
            }
        }
    }

    @Test
    fun `no rows means no rail at all`() {
        setRail(emptyList())
        composeTestRule.onNodeWithTag("public_collections_rail").assertDoesNotExist()
    }

    @Test
    fun `the rail names the shelf and shows the shared ranking data`() {
        setRail(listOf(rated))

        composeTestRule.onNodeWithText("Добірки слухачів").assertIsDisplayed()
        composeTestRule.onNodeWithText("Магія").assertIsDisplayed()
        composeTestRule.onNodeWithText("4.5 · 2 оцінки").assertIsDisplayed()

        // #1546 — the rail lives on the Огляд paper root: 16 dp page grid,
        // not the legacy 16 dp one.
        val title = composeTestRule.onNodeWithText("Добірки слухачів")
            .getUnclippedBoundsInRoot()
        val firstCard = composeTestRule.onNodeWithTag("rail_collection_doc-1")
            .getUnclippedBoundsInRoot()
        assertTrue(
            "the rail title starts at ${title.left}, expected 16 dp",
            abs(title.left.value - 16f) <= 0.5f
        )
        assertTrue(
            "the first rail card starts at ${firstCard.left}, expected 16 dp",
            abs(firstCard.left.value - 16f) <= 0.5f
        )
    }

    @Test
    fun `the rail opens a collection and its curator`() {
        var opened: String? = null
        var curator: String? = null
        setRail(listOf(rated), onOpen = { opened = it }, onOpenCurator = { curator = it })

        composeTestRule.onNodeWithTag("rail_collection_doc-1").performClick()
        assertEquals("doc-1", opened)

        composeTestRule.onNodeWithTag("rail_curator_doc-1").performClick()
        assertEquals("author-1", curator)
    }

    @Test
    fun `the curator profile lists visible collections and opens them`() {
        var opened: String? = null
        composeTestRule.setContent {
            AudiobookTheme(darkTheme = true) {
                CuratorProfileContent(
                    pseudonym = "Слухач",
                    rows = listOf(rated),
                    onOpen = { opened = it }
                )
            }
        }

        composeTestRule.onNodeWithTag("curator_profile_pseudonym").assertIsDisplayed()
        composeTestRule.onNodeWithText("Слухач").assertIsDisplayed()
        composeTestRule.onNodeWithTag("curator_collection_doc-1").performClick()
        assertEquals("doc-1", opened)
    }

    @Test
    fun `a curator with nothing visible says so honestly`() {
        composeTestRule.setContent {
            AudiobookTheme(darkTheme = true) {
                CuratorProfileContent(pseudonym = "Слухач", rows = emptyList(), onOpen = {})
            }
        }

        composeTestRule.onNodeWithTag("curator_profile_empty").assertIsDisplayed()
    }

    private fun setProfile(
        rows: List<CollectionWithBookRow>,
        showcase: List<ShowcaseAwardSnapshot>
    ) {
        composeTestRule.setContent {
            AudiobookTheme(darkTheme = true) {
                CuratorProfileContent(
                    pseudonym = "Слухач",
                    rows = rows,
                    showcase = showcase,
                    onOpen = {}
                )
            }
        }
    }

    @Test
    fun `the profile shows the awards the curator published`() {
        setProfile(
            rows = listOf(rated),
            showcase = listOf(
                ShowcaseAwardSnapshot("first_book", "Перша книга"),
                ShowcaseAwardSnapshot("night_watch", "Нічний вартовий")
            )
        )

        composeTestRule.onNodeWithTag("curator_profile_showcase").assertIsDisplayed()
        composeTestRule.onNodeWithTag("curator_profile_showcase_heading").assertIsDisplayed()
        composeTestRule.onNodeWithTag("curator_profile_award_first_book").assertIsDisplayed()
        composeTestRule.onNodeWithTag("curator_profile_award_night_watch").assertIsDisplayed()
        composeTestRule.onNodeWithText("Нічний вартовий").assertIsDisplayed()
    }

    @Test
    fun `a curator who published no showcase gets no showcase section`() {
        setProfile(rows = listOf(rated), showcase = emptyList())

        // Not merely empty: absent. An empty heading would be a shelf.
        composeTestRule.onNodeWithTag("curator_profile_showcase").assertDoesNotExist()
        composeTestRule.onNodeWithTag("curator_collection_doc-1").assertIsDisplayed()
    }

    @Test
    fun `a profile with no publications shows no showcase even if one is handed in`() {
        // #705 criterion 4, as a structural rule rather than an implication:
        // the showcase rides on the collections, so a profile with none cannot
        // show awards however the caller calls it.
        setProfile(
            rows = emptyList(),
            showcase = listOf(ShowcaseAwardSnapshot("first_book", "Перша книга"))
        )

        composeTestRule.onNodeWithTag("curator_profile_empty").assertIsDisplayed()
        composeTestRule.onNodeWithTag("curator_profile_showcase").assertDoesNotExist()
        composeTestRule.onNodeWithTag("curator_profile_award_first_book").assertDoesNotExist()
    }

    @Test
    fun `a curator with 25 collections scrolls to the last one`() {
        val rows = (0 until 25).map { index ->
            rated.copy(documentId = "doc-$index", title = "Добірка $index")
        }
        composeTestRule.setContent {
            AudiobookTheme(darkTheme = true) {
                Box(Modifier.height(320.dp)) {
                    CuratorProfileContent(
                        pseudonym = "Слухач",
                        rows = rows,
                        onOpen = {}
                    )
                }
            }
        }

        composeTestRule
            .onNodeWithTag("curator_collection_doc-24")
            .performScrollTo()
            .assertIsDisplayed()
    }

    @Test
    fun `a curator with 25 collections at 200 percent font scrolls to the last one`() {
        val rows = (0 until 25).map { index ->
            rated.copy(documentId = "doc-$index", title = "Добірка $index")
        }
        composeTestRule.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density.density, fontScale = 2f)
            ) {
                AudiobookTheme(darkTheme = true) {
                    Box(Modifier.height(320.dp)) {
                        CuratorProfileContent(
                            pseudonym = "Слухач",
                            rows = rows,
                            onOpen = {}
                        )
                    }
                }
            }
        }

        composeTestRule
            .onNodeWithTag("curator_collection_doc-24")
            .performScrollTo()
            .assertIsDisplayed()
    }
}
