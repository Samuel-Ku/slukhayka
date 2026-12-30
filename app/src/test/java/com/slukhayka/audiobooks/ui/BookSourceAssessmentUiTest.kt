package com.slukhayka.audiobooks.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import com.slukhayka.audiobooks.data.metadata.SourceContentAssessment
import com.slukhayka.audiobooks.data.metadata.SourceContentConfidence
import com.slukhayka.audiobooks.data.metadata.SourceContentFinding
import com.slukhayka.audiobooks.testing.EnglishChromeWalk
import com.slukhayka.audiobooks.ui.screens.BookDetailSourcePresentation
import com.slukhayka.audiobooks.ui.screens.bookdetail.SourceAssessmentActions
import com.slukhayka.audiobooks.ui.screens.bookdetail.WorkSourceRowCard
import com.slukhayka.audiobooks.ui.theme.AudiobookTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "uk-rUA", sdk = [36])
class BookSourceAssessmentUiTest {

    @get:Rule
    val compose = createComposeRule()

    private fun source(
        id: String = "soundbooks",
        editionId: String? = "edition-1",
        assessmentSourceId: String? = "soundbooks",
        assessment: SourceContentAssessment? = null
    ) = BookDetailSourcePresentation(
        sourceId = id,
        name = id,
        url = "https://$id.example/book",
        streamOnly = false,
        rating = null,
        isCurrent = true,
        selectable = false,
        differingDescription = null,
        differingNarrator = null,
        differingGenres = emptyList(),
        editionId = editionId,
        assessmentSourceId = assessmentSourceId,
        assessment = assessment
    )

    private fun render(
        source: BookDetailSourcePresentation,
        actions: SourceAssessmentActions? = null,
        workTitle: String = "Книга"
    ) {
        compose.setContent {
            AudiobookTheme(darkTheme = true) {
                Surface(color = MaterialTheme.colorScheme.background) {
                    WorkSourceRowCard(source = source, workTitle = workTitle, assessmentActions = actions)
                }
            }
        }
    }

    @Test
    fun reportMarksSuspicionLocallyWithTheChosenProblem() {
        var reported: Triple<SourceContentFinding, String, String>? = null
        var rechecked: SourceContentFinding? = null
        val actions = SourceAssessmentActions(
            onReport = { target, finding, evidence ->
                reported = Triple(finding, evidence, target.assessmentSourceId.orEmpty())
            },
            onRecheckAfterListening = { _, finding, _ -> rechecked = finding }
        )
        render(source(), actions)

        compose.onNodeWithText("Ще не перевірено", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("source_report_problem_soundbooks").performClick()
        compose.onNodeWithTag("source_report_dialog").assertExists()
        compose.onNodeWithTag("source_report_confirm").assertIsNotEnabled()
        compose.onNodeWithTag("source_finding_EXCERPT").performClick()
        compose.onNodeWithTag("source_assessment_evidence").performTextInput("Only chapter one is audible")
        compose.onNodeWithTag("source_report_confirm").performClick()

        assertEquals(
            Triple(SourceContentFinding.EXCERPT, "Only chapter one is audible", "soundbooks"),
            reported
        )
        assertNull(rechecked)
    }

    @Test
    fun recheckRequiresExplicitHeardConfirmationBeforePublishing() {
        var confirmed: Pair<SourceContentFinding, String>? = null
        val actions = SourceAssessmentActions(
            onReport = { _, _, _ -> },
            onRecheckAfterListening = { _, finding, evidence -> confirmed = finding to evidence }
        )
        render(source(), actions)

        compose.onNodeWithTag("source_recheck_after_listening_soundbooks").performClick()
        compose.onNodeWithTag("source_recheck_dialog").assertExists()
        compose.onNodeWithTag("source_recheck_confirm").assertIsNotEnabled()
        compose.onNodeWithTag("source_finding_WRONG_WORK").performScrollTo().performClick()
        compose.onNodeWithTag("source_recheck_confirm").assertIsNotEnabled()
        compose.onNodeWithTag("source_recheck_heard").performScrollTo().performClick()
        compose.onNodeWithTag("source_recheck_confirm").performClick()

        assertEquals(
            SourceContentFinding.WRONG_WORK,
            confirmed?.first
        )
        assertEquals(
            "Слухач підтвердив після прослуховування: Інший твір",
            confirmed?.second
        )
    }

    @Test
    fun confirmedStatesDistinguishFindingAndKeepAlternateSourceVisible() {
        val blocked = source(
            assessment = SourceContentAssessment(
                "soundbooks", "edition-1", SourceContentFinding.WRONG_WORK,
                SourceContentConfidence.CONFIRMED, 1_701_786_600_000L, "Heard opening of another book"
            )
        )
        val healthy = source(
            id = "sluhay",
            assessmentSourceId = "sluhay",
            assessment = SourceContentAssessment(
                "sluhay", "edition-1", SourceContentFinding.FULL_TEXT,
                SourceContentConfidence.CONFIRMED, 1_701_786_700_000L, "Heard all chapters"
            )
        )
        val actions = SourceAssessmentActions(
            onReport = { _, _, _ -> },
            onRecheckAfterListening = { _, _, _ -> }
        )
        compose.setContent {
            AudiobookTheme(darkTheme = true) {
                Surface(color = MaterialTheme.colorScheme.background) {
                    Column {
                        WorkSourceRowCard(blocked, "Книга", actions)
                        WorkSourceRowCard(healthy, "Книга", actions)
                    }
                }
            }
        }

        compose.onAllNodesWithText("Підтверджена підміна · джерело заблоковано", useUnmergedTree = true)
            .assertCountEquals(1)
        compose.onNodeWithText("Інший твір · Підтверджено", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("Підстава: Heard opening of another book", useUnmergedTree = true).assertExists()
        compose.onAllNodesWithText("Перевірено", useUnmergedTree = true).assertCountEquals(1)
        compose.onNodeWithText("Повний текст · Підтверджено", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("source_report_problem_sluhay").assertExists()
        compose.onNodeWithTag("source_recheck_after_listening_sluhay").assertExists()
    }

    @Test
    fun blockedRowKeepsRecheckAndCanOpenItsExactSource() {
        var opened: BookDetailSourcePresentation? = null
        var rechecked: Pair<String, SourceContentFinding>? = null
        val blocked = source(
            assessment = SourceContentAssessment(
                "soundbooks", "edition-1", SourceContentFinding.WRONG_WORK,
                SourceContentConfidence.CONFIRMED, 1_701_786_600_000L, "Heard opening of another book"
            )
        )
        val actions = SourceAssessmentActions(
            onReport = { _, _, _ -> },
            onRecheckAfterListening = { target, finding, _ ->
                rechecked = listOfNotNull(target.assessmentSourceId, target.editionId, target.url)
                    .joinToString("|") to finding
            },
            onOpenSource = { opened = it }
        )
        render(blocked, actions)

        compose.onNodeWithTag("source_open_soundbooks").performClick()
        assertEquals(blocked.url, opened?.url)
        assertEquals("soundbooks", opened?.assessmentSourceId)
        assertEquals("edition-1", opened?.editionId)
        compose.onNodeWithTag("source_recheck_after_listening_soundbooks").performClick()
        compose.onNodeWithTag("source_finding_FULL_TEXT").performScrollTo().performClick()
        compose.onNodeWithTag("source_recheck_heard").performScrollTo().performClick()
        compose.onNodeWithTag("source_recheck_confirm").performClick()

        assertEquals("soundbooks|edition-1|${blocked.url}", rechecked?.first)
        assertEquals(SourceContentFinding.FULL_TEXT, rechecked?.second)
    }

    @Test
    @Config(qualifiers = "en-rUS", sdk = [36])
    fun sourceAssessmentChromeUsesEnglishResources() {
        val actions = SourceAssessmentActions(
            onReport = { _, _, _ -> },
            onRecheckAfterListening = { _, _, _ -> }
        )
        render(source(), actions, workTitle = "Book")

        compose.onNodeWithText("Not checked yet", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("Open source", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("Report a problem", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("Recheck after listening", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("source_report_problem_soundbooks").performClick()
        compose.onNodeWithText("Excerpt", useUnmergedTree = true).assertExists()
        EnglishChromeWalk.assertNoCyrillic(compose, "source assessment")
    }
}
