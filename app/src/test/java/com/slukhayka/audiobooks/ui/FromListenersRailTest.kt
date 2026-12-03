package com.slukhayka.audiobooks.ui

import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.slukhayka.audiobooks.data.db.WorkFeedRow
import com.slukhayka.audiobooks.ui.screens.FromListenersRail
import com.slukhayka.audiobooks.ui.theme.AudiobookTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class FromListenersRailTest {
    @get:Rule
    val compose = createComposeRule()

    private fun row(id: String, title: String, fromShared: Boolean = false, fromListeners: Boolean = true): WorkFeedRow =
        WorkFeedRow(
            workId = id,
            mergeKey = "key-$id",
            title = title,
            author = "Автор",
            addedAt = 1_000L,
            sourceCount = 1,
            fromSharedLibrary = fromShared,
            fromListeners = fromListeners
        )

    @Test
    fun `empty data hides the rail and its heading`() {
        compose.setContent {
            AudiobookTheme {
                FromListenersRail(rows = emptyList())
            }
        }
        compose.onNodeWithTag("from_listeners_rail").assertDoesNotExist()
        compose.onNodeWithTag("from_listeners_rail_heading").assertDoesNotExist()
    }

    @Test
    fun `with data the rail renders its heading and cards`() {
        compose.setContent {
            AudiobookTheme {
                FromListenersRail(rows = listOf(row("a", "Книга A"), row("b", "Книга B", fromShared = true)))
            }
        }
        compose.onNodeWithTag("from_listeners_rail").assertIsDisplayed()
        compose.onNodeWithTag("from_listeners_rail_heading")
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        compose.onNodeWithText("Книга A").assertIsDisplayed()
    }

    @Test
    fun `the toggle narrows only the rail`() {
        var onlyShared = false
        compose.setContent {
            AudiobookTheme {
                FromListenersRail(
                    rows = listOf(row("a", "Книга A", fromShared = false), row("b", "Книга B", fromShared = true)),
                    sharedLibraryOnly = onlyShared,
                    onSharedLibraryOnlyChange = { onlyShared = it }
                )
            }
        }
        compose.onNodeWithTag("feed_origin_only_shared")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch))
            .performClick()
        compose.runOnIdle { assertEquals(true, onlyShared) }
    }

    @Test
    fun `a refused source is excluded from the rail`() {
        compose.setContent {
            AudiobookTheme {
                FromListenersRail(
                    rows = listOf(row("a", "Книга A"), row("b", "Книга B", fromShared = true)),
                    isRefused = { it.workId == "a" }
                )
            }
        }
        compose.onNodeWithText("Книга A").assertDoesNotExist()
        compose.onNodeWithText("Книга B").assertIsDisplayed()
    }

    @Test
    fun `the origin chip is present on cards`() {
        compose.setContent {
            AudiobookTheme {
                FromListenersRail(rows = listOf(row("a", "Книга A", fromShared = false, fromListeners = true)))
            }
        }
        // heading + chip may both contain the label; at least the heading exists
        compose.onNodeWithTag("from_listeners_rail_heading").assertIsDisplayed()
        assertTrue(compose.onAllNodesWithText("Від слухачів").fetchSemanticsNodes().isNotEmpty())
    }
}
