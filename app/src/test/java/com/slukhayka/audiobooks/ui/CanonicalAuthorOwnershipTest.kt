package com.slukhayka.audiobooks.ui

import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import com.slukhayka.audiobooks.data.authors.AuthorSummary
import com.slukhayka.audiobooks.data.db.WorkEntity
import com.slukhayka.audiobooks.ui.screens.CanonicalAuthorContent
import com.slukhayka.audiobooks.ui.theme.AudiobookTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * #736 / ADR-0041 — the person page leads with the listener's own Медіатека
 * Works and marks the Дзеркало neighbours it can still add by tap; when
 * ownership is not known nothing is marked.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class, qualifiers = "uk-rUA-w411dp-h2000dp-normal-long-notround-any-420dpi-keyshidden-nonav", sdk = [36])
class CanonicalAuthorOwnershipTest {

    @get:Rule
    val compose = createComposeRule()

    private val author = AuthorSummary(
        id = "author-shevchenko",
        displayName = "Тарас Шевченко",
        normalizedName = "тарас шевченко",
        workCount = 2
    )

    private fun work(id: String, title: String) =
        WorkEntity(id = id, mergeKey = id, title = title, author = "Тарас Шевченко", addedAt = 1L)

    @Test
    fun `work rows are canonical merged book rows that open the work`() {
        val owned = work("w1", "Кобзар").copy(
            coverImageUrl = "https://example.invalid/kobzar.jpg",
            author = "Тарас Шевченко"
        )
        var opened: String? = null
        compose.setContent {
            AudiobookTheme {
                CanonicalAuthorContent(
                    author = author,
                    works = listOf(owned),
                    onWorkClick = { opened = it.id },
                    ownedWorkIds = setOf("w1")
                )
            }
        }
        compose.waitForIdle()

        val row = compose.onNodeWithTag("author_work_w1")
        row.assertHeightIsAtLeast(76.dp)
        row.assertTextContains("Кобзар")
        row.assertTextContains("Тарас Шевченко")
        row.assertHasClickAction()
        row.performClick()
        assertEquals("w1", opened)
    }

    @Test
    fun `owned works lead and mirror neighbours are marked`() {
        val owned = work("w1", "Кобзар")
        val mirror = work("w2", "Гайдамаки")
        compose.setContent {
            AudiobookTheme {
                CanonicalAuthorContent(
                    author = author,
                    works = listOf(mirror, owned),
                    onWorkClick = {},
                    ownedWorkIds = setOf("w1")
                )
            }
        }
        compose.waitForIdle()

        val ownedTop = compose.onNodeWithText("Кобзар").getBoundsInRoot().top
        val mirrorTop = compose.onNodeWithText("Гайдамаки").getBoundsInRoot().top
        assertTrue("an owned Work leads its author's page", ownedTop < mirrorTop)
        assertEquals(1, compose.onAllNodesWithText("З Дзеркала").fetchSemanticsNodes().size)
    }

    @Test
    fun `unknown ownership marks nothing and keeps the given order`() {
        val first = work("w1", "Кобзар")
        val second = work("w2", "Гайдамаки")
        compose.setContent {
            AudiobookTheme {
                CanonicalAuthorContent(
                    author = author,
                    works = listOf(first, second),
                    onWorkClick = {},
                    ownedWorkIds = null
                )
            }
        }
        compose.waitForIdle()

        assertEquals(0, compose.onAllNodesWithText("З Дзеркала").fetchSemanticsNodes().size)
        assertTrue(
            compose.onNodeWithText("Кобзар").getBoundsInRoot().top <
                compose.onNodeWithText("Гайдамаки").getBoundsInRoot().top
        )
    }
}
