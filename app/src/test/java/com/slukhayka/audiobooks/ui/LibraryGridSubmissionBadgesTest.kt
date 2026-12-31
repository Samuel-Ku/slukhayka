package com.slukhayka.audiobooks.ui

import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.slukhayka.audiobooks.R
import com.slukhayka.audiobooks.testing.TestDataFactory
import com.slukhayka.audiobooks.ui.library.LibraryBook
import com.slukhayka.audiobooks.ui.library.buildLibraryBooks
import com.slukhayka.audiobooks.ui.screens.LibraryBookCard
import com.slukhayka.audiobooks.ui.theme.AudiobookTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * #2012 — the submission states the list already shows must also land on the
 * grid tile and must be spoken by the card in BOTH modes.
 *
 * The card clears its descendants' semantics, so the visible chip is queried in
 * the unmerged tree while its label is read off the card's own state
 * description — exactly what TalkBack announces. The tile's height is measured
 * across every state to prove the badge rides the artwork instead of opening a
 * second row, and an ordinary tile is checked for the absence of the badge.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class, sdk = [36])
class LibraryGridSubmissionBadgesTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private val book: LibraryBook = run {
        val books = TestDataFactory.dataBooks()
        val chapters = TestDataFactory.dataChapters(books)
        buildLibraryBooks(
            books = books,
            progressList = TestDataFactory.seedPlaybackProgress(
                books,
                chapterIndex = 1,
                positionSeconds = 300L
            ),
            chaptersByBook = chapters.groupBy { it.bookId }
        ).first()
    }

    private val cardTag: String get() = "library_book_item_${book.book.id}"

    private var grid by mutableStateOf(true)
    private var awaiting by mutableStateOf(false)
    private var watching by mutableStateOf(false)
    private var deferred by mutableStateOf(false)
    private var badge by mutableStateOf(SubmissionBadge.NONE)

    private data class StateCase(
        val labelRes: Int,
        val tag: String,
        val awaitingPlayback: Boolean = false,
        val watchingSource: Boolean = false,
        val deferredPublication: Boolean = false,
        val submissionBadge: SubmissionBadge = SubmissionBadge.NONE
    )

    private fun render() {
        composeTestRule.setContent {
            AudiobookTheme(darkTheme = true) {
                Surface(color = MaterialTheme.colorScheme.background) {
                    Box(Modifier.width(124.dp)) {
                        LibraryBookCard(
                            book = book,
                            grid = grid,
                            awaitingPlayback = awaiting,
                            watchingSource = watching,
                            deferredPublication = deferred,
                            submissionBadge = badge,
                            onClick = {}
                        )
                    }
                }
            }
        }
    }

    private fun setState(
        gridMode: Boolean = true,
        awaitingPlayback: Boolean = false,
        watchingSource: Boolean = false,
        deferredPublication: Boolean = false,
        submissionBadge: SubmissionBadge = SubmissionBadge.NONE
    ) {
        composeTestRule.runOnIdle {
            grid = gridMode
            awaiting = awaitingPlayback
            watching = watchingSource
            deferred = deferredPublication
            badge = submissionBadge
        }
        composeTestRule.waitForIdle()
    }

    private fun string(resId: Int): String =
        ApplicationProvider.getApplicationContext<Context>().getString(resId)

    private fun tileHeight(): Float {
        val bounds = composeTestRule.onNodeWithTag(cardTag).getUnclippedBoundsInRoot()
        return bounds.bottom.value - bounds.top.value
    }

    private fun spokenState(): String =
        composeTestRule.onNodeWithTag(cardTag)
            .fetchSemanticsNode()
            .config
            .getOrNull(SemanticsProperties.StateDescription)
            .orEmpty()

    private fun submissionTagPrefixes(): SemanticsMatcher =
        SemanticsMatcher("testTag starts with submission_") { node ->
            node.config.getOrNull(SemanticsProperties.TestTag)?.startsWith("submission_") == true
        }

    @Test
    fun `the ordinary grid tile wears no submission badge`() {
        render()

        composeTestRule.onAllNodes(submissionTagPrefixes(), useUnmergedTree = true)
            .assertCountEquals(0)
    }

    @Test
    fun `the grid tile shows every submission state`() {
        render()

        val cases = listOf(
            StateCase(
                labelRes = R.string.submission_awaiting_badge,
                tag = "submission_awaiting_badge_${book.book.id}",
                awaitingPlayback = true
            ),
            StateCase(
                labelRes = R.string.submission_watching_source,
                tag = "submission_watching_badge_${book.book.id}",
                watchingSource = true
            ),
            StateCase(
                labelRes = R.string.submission_deferred_publication_badge,
                tag = "submission_deferred_publication_badge_${book.book.id}",
                deferredPublication = true
            ),
            StateCase(
                labelRes = R.string.submission_badge_rejected,
                tag = "submission_badge_rejected_${book.book.id}",
                submissionBadge = SubmissionBadge.REJECTED
            )
        )

        for (case in cases) {
            setState(
                awaitingPlayback = case.awaitingPlayback,
                watchingSource = case.watchingSource,
                deferredPublication = case.deferredPublication,
                submissionBadge = case.submissionBadge
            )
            composeTestRule.onNodeWithTag(case.tag, useUnmergedTree = true).assertIsDisplayed()
            composeTestRule.onNodeWithText(string(case.labelRes), useUnmergedTree = true)
                .assertIsDisplayed()
        }
    }

    @Test
    fun `the grid tile keeps one height across every submission state`() {
        render()
        val plainHeight = tileHeight()

        // The ordinary tile is the baseline the other four must not move.
        setState(awaitingPlayback = true)
        assertEquals("awaiting must not open a second tile row", plainHeight, tileHeight())
        setState(watchingSource = true)
        assertEquals("watching must not open a second tile row", plainHeight, tileHeight())
        setState(deferredPublication = true)
        assertEquals("deferred must not open a second tile row", plainHeight, tileHeight())
        setState(submissionBadge = SubmissionBadge.REJECTED)
        assertEquals("a rejection must not open a second tile row", plainHeight, tileHeight())
        setState()
        assertEquals("the ordinary tile is the same once the badge is gone", plainHeight, tileHeight())
    }

    @Test
    fun `TalkBack hears every submission state in both modes`() {
        render()

        val cases = listOf(
            StateCase(
                labelRes = R.string.submission_awaiting_badge,
                tag = "",
                awaitingPlayback = true
            ),
            StateCase(
                labelRes = R.string.submission_watching_source,
                tag = "",
                watchingSource = true
            ),
            StateCase(
                labelRes = R.string.submission_deferred_publication_badge,
                tag = "",
                deferredPublication = true
            ),
            StateCase(
                labelRes = R.string.submission_badge_pending_moderation,
                tag = "",
                submissionBadge = SubmissionBadge.PENDING_MODERATION
            ),
            StateCase(
                labelRes = R.string.submission_badge_in_shared_base,
                tag = "",
                submissionBadge = SubmissionBadge.IN_SHARED_BASE
            ),
            StateCase(
                labelRes = R.string.submission_badge_rejected,
                tag = "",
                submissionBadge = SubmissionBadge.REJECTED
            )
        )

        for (gridMode in listOf(true, false)) {
            for (case in cases) {
                setState(
                    gridMode = gridMode,
                    awaitingPlayback = case.awaitingPlayback,
                    watchingSource = case.watchingSource,
                    deferredPublication = case.deferredPublication,
                    submissionBadge = case.submissionBadge
                )
                assertTrue(
                    "grid=$gridMode must announce ${string(case.labelRes)}: ${spokenState()}",
                    spokenState().contains(string(case.labelRes))
                )
            }

            setState(
                gridMode = gridMode,
                awaitingPlayback = true,
                watchingSource = true,
                deferredPublication = true,
                submissionBadge = SubmissionBadge.REJECTED
            )
            val allLabels = listOf(
                R.string.submission_awaiting_badge,
                R.string.submission_watching_source,
                R.string.submission_deferred_publication_badge,
                R.string.submission_badge_rejected
            )
            for (labelRes in allLabels) {
                assertTrue(
                    "grid=$gridMode must keep every active state in the spoken card: ${spokenState()}",
                    spokenState().contains(string(labelRes))
                )
            }
        }
    }
}
