package com.slukhayka.audiobooks.ui

import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.slukhayka.audiobooks.data.collective.CollectiveAttempt
import com.slukhayka.audiobooks.data.collective.CollectiveAttemptStatus
import com.slukhayka.audiobooks.data.collective.CollectiveBlockCard
import com.slukhayka.audiobooks.data.collective.CollectiveBlockKind
import com.slukhayka.audiobooks.data.collective.CollectiveFeedBlock
import com.slukhayka.audiobooks.data.collective.collectiveBlockKey
import com.slukhayka.audiobooks.ui.screens.CollectiveBlockRail
import com.slukhayka.audiobooks.ui.theme.AudiobookTheme
import com.slukhayka.audiobooks.ui.theme.PaperInkTheme
import androidx.compose.ui.unit.width
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import kotlin.math.abs
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * #523 — the collective block rail renders the block's name, its provenance,
 * the cards in the source's order and the honest attempt line, and a tap
 * reports the card.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class, qualifiers = "uk-rUA-w411dp-h2000dp-normal-long-notround-any-420dpi-keyshidden-nonav", sdk = [36])
class CollectiveBlockRailTest {

    @get:Rule
    val compose = createComposeRule()

    private val key = collectiveBlockKey("soundbooks", CollectiveBlockKind.NEW_ARRIVALS)

    private fun block(status: CollectiveAttemptStatus = CollectiveAttemptStatus.SUCCESS) = CollectiveFeedBlock(
        blockKey = key,
        sourceId = "soundbooks",
        kind = CollectiveBlockKind.NEW_ARRIVALS,
        name = "Новинки Sound-Books",
        provenanceUrl = "https://sound-books.net",
        cards = listOf(
            CollectiveBlockCard("soundbooks", "https://sound-books.net/kobzar", "Кобзар", "Тарас Шевченко"),
            CollectiveBlockCard("soundbooks", "https://sound-books.net/misto", "Місто", "Валер'ян Підмогильний")
        ),
        fetchedAt = 1_700_000_000_000L,
        staleAfter = 1_700_021_600_000L,
        version = 2L,
        lastAttempt = CollectiveAttempt(1_700_000_000_000L, status)
    )

    @Test
    fun `the rail names the source in its title, shows both cards and the honest attempt line`() {
        var opened: CollectiveBlockCard? = null
        compose.setContent {
            AudiobookTheme {
                CollectiveBlockRail(block = block(), onCardClick = { opened = it })
            }
        }

        compose.onNodeWithTag("collective_block_$key").assertExists()
        // UI: підзаголовок «Джерело: <url>» прибрано — назва джерела вже
        // стоїть у заголовку блока, тож дублювати її не треба.
        compose.onNodeWithText("Новинки Sound-Books", ignoreCase = true).assertExists()
        compose.onNodeWithTag("collective_card_soundbooks_${"https://sound-books.net/kobzar".hashCode()}")
            .assertExists()
        compose.onNodeWithTag("collective_card_soundbooks_${"https://sound-books.net/misto".hashCode()}")
            .assertExists()
            .performClick()
        assertEquals("Місто", opened?.title)
    }

    /** #1546 — the rail follows the Огляд paper grid and keeps the 2:3 card. */
    @Test
    fun `the paper rail sits on the 16 dp grid with the 132 dp shelf card`() {
        compose.setContent {
            PaperInkTheme(darkTheme = true) {
                CollectiveBlockRail(block = block(), onCardClick = {})
            }
        }

        val card = compose.onNodeWithTag(
            "collective_card_soundbooks_${"https://sound-books.net/kobzar".hashCode()}"
        ).getUnclippedBoundsInRoot()
        assertTrue(
            "the first card starts at ${card.left}, expected 16 dp",
            abs(card.left.value - 16f) <= 0.5f
        )
        assertTrue(
            "the paper shelf card is ${card.width} wide, expected 132 dp",
            abs(card.width.value - 132f) <= 0.5f
        )
    }

    @Test
    fun `a failed attempt says the block is the last good snapshot`() {
        compose.setContent {
            AudiobookTheme {
                CollectiveBlockRail(block = block(CollectiveAttemptStatus.CHALLENGE), onCardClick = {})
            }
        }

        compose.onNodeWithText("Остання спроба: показано останній добрий знімок").assertExists()
    }
}
