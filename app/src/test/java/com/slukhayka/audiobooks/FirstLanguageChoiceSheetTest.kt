package com.slukhayka.audiobooks

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import com.slukhayka.audiobooks.testing.assertNamedCheckboxRow
import com.slukhayka.audiobooks.ui.screens.FirstLanguageChoiceContent
import com.slukhayka.audiobooks.ui.theme.AudiobookTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Spec-51 (#742) T2 — the one-time First Language Choice: every language with
 * content is offered (checked by default), and every action answers terminally.
 * The extracted [FirstLanguageChoiceContent] is the seam — no Dialog window is
 * hosted.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class, sdk = [36])
class FirstLanguageChoiceSheetTest {

    @get:Rule
    val compose = createComposeRule()

    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    private fun text(id: Int): String = context.getString(id)

    private fun setContent(
        languages: List<String> = listOf("uk", "en", "de"),
        onUkrainianOnly: () -> Unit = {},
        onDone: (Set<String>) -> Unit = {}
    ) {
        compose.setContent {
            AudiobookTheme {
                FirstLanguageChoiceContent(
                    languages = languages,
                    onUkrainianOnly = onUkrainianOnly,
                    onDone = onDone
                )
            }
        }
    }

    @Test
    fun `asks the question, lists every content language and both actions`() {
        setContent()

        compose.onNodeWithText(text(R.string.first_language_choice_welcome)).assertExists()
        compose.onNodeWithText(text(R.string.first_language_choice_title)).assertExists()
        compose.onNodeWithText(text(R.string.first_language_choice_body)).assertExists()
        compose.onNodeWithTag("first_language_choice_uk").assertExists()
        compose.onNodeWithTag("first_language_choice_en").assertExists()
        compose.onNodeWithTag("first_language_choice_de").assertExists()
        compose.onNodeWithText(text(R.string.first_language_choice_skip)).assertExists()
        compose.onNodeWithText(text(R.string.first_language_choice_ukrainian_only)).assertExists()
        compose.onNodeWithText(text(R.string.first_language_choice_all)).assertExists()
        compose.onNodeWithText(text(R.string.first_language_choice_done)).assertExists()
    }

    @Test
    fun `Uusi action answers with the empty selection`() {
        var done: Set<String>? = null
        setContent(onDone = { done = it })

        compose.onNodeWithText(text(R.string.first_language_choice_all))
            .performScrollTo()
            .performClick()

        assertEquals(emptySet<String>(), done)
    }

    @Test
    fun `Ukrainian only action is wired`() {
        var ukOnly = false
        setContent(onUkrainianOnly = { ukOnly = true })

        compose.onNodeWithText(text(R.string.first_language_choice_ukrainian_only))
            .performScrollTo()
            .performClick()

        assertTrue(ukOnly)
    }

    @Test
    fun `Ukrainian shortcut is absent when uk has no content`() {
        setContent(languages = listOf("en", "de"))

        compose.onNodeWithTag("first_language_choice_uk").assertDoesNotExist()
        compose.onNodeWithText(text(R.string.first_language_choice_ukrainian_only)).assertDoesNotExist()
        compose.onNodeWithText(text(R.string.first_language_choice_all))
            .performScrollTo()
            .assertIsDisplayed()
    }

    @Test
    fun `everything left on means Uusi - the empty selection`() {
        var done: Set<String>? = null
        setContent(onDone = { done = it })

        compose.onNodeWithText(text(R.string.first_language_choice_done)).performClick()

        // «Усі мови» is carried as the empty selection, so a language that gains
        // content later appears without asking again.
        assertEquals(emptySet<String>(), done)
    }

    @Test
    fun `skip after changing selection still answers with the empty selection`() {
        var done: Set<String>? = null
        setContent(onDone = { done = it })

        compose.onNodeWithTag("first_language_choice_en").performScrollTo().performClick()
        compose.onNodeWithTag("first_language_choice_en").assertIsOff()
        compose.onNodeWithText(text(R.string.first_language_choice_skip))
            .performScrollTo()
            .performClick()

        assertEquals(emptySet<String>(), done)
    }

    @Test
    fun `each language is one named checkbox and tapping its label toggles it`() {
        var done: Set<String>? = null
        setContent(languages = listOf("uk", "en", "de"), onDone = { done = it })

        val english = context.getString(R.string.content_language_en)
        // #1809 — the row USED to carry a clickable AND a live checkbox, so
        // TalkBack found two toggles for one choice; both checks below catch
        // that regression.
        compose.assertNamedCheckboxRow("first_language_choice_en", english)
        compose.onNodeWithTag("first_language_choice_en").performScrollTo().assertIsOn()

        compose.onNodeWithText(english).performScrollTo().performClick()
        compose.onNodeWithText(text(R.string.first_language_choice_done)).performClick()

        assertEquals(setOf("uk", "de"), done)
    }

    @Test
    fun `unchecking the other languages narrows to the one left`() {
        var done: Set<String>? = null
        setContent(languages = listOf("uk", "en", "de"), onDone = { done = it })

        compose.onNodeWithTag("first_language_choice_uk").performScrollTo().performClick()
        compose.onNodeWithTag("first_language_choice_en").performScrollTo().performClick()
        compose.onNodeWithText(text(R.string.first_language_choice_done)).performClick()

        assertEquals(setOf("de"), done)
    }

    @Test
    fun `unchecking every language disables done and shows the hint`() {
        var done: Set<String>? = null
        val doneLabel = text(R.string.first_language_choice_done)
        val hint = text(R.string.first_language_choice_hint)
        setContent(languages = listOf("uk", "en"), onDone = { done = it })

        compose.onNodeWithText(doneLabel).assertIsEnabled()
        compose.onNodeWithText(hint).assertDoesNotExist()

        compose.onNodeWithText(text(R.string.first_language_choice_clear)).performScrollTo().performClick()
        compose.onNodeWithTag("first_language_choice_uk").assertIsOff()
        compose.onNodeWithTag("first_language_choice_en").assertIsOff()
        compose.onNodeWithText(doneLabel).assertIsNotEnabled()
        compose.onNodeWithText(hint).performScrollTo().assertIsDisplayed()

        compose.onNodeWithTag("first_language_choice_en").performScrollTo().performClick()
        compose.onNodeWithText(doneLabel).assertIsEnabled()
        compose.onNodeWithText(hint).assertDoesNotExist()

        compose.onNodeWithText(doneLabel).performClick()
        assertEquals(setOf("en"), done)
    }

    @Test
    fun `rotation keeps the changed selection via StateRestorationTester`() {
        val restoration = StateRestorationTester(compose)
        var done: Set<String>? = null
        restoration.setContent {
            AudiobookTheme {
                FirstLanguageChoiceContent(
                    languages = listOf("uk", "en", "de"),
                    onUkrainianOnly = {},
                    onDone = { done = it }
                )
            }
        }

        compose.onNodeWithTag("first_language_choice_en").performScrollTo().performClick()
        compose.onNodeWithTag("first_language_choice_en").assertIsOff()

        restoration.emulateSavedInstanceStateRestore()
        compose.waitForIdle()

        compose.onNodeWithTag("first_language_choice_uk").assertIsOn()
        compose.onNodeWithTag("first_language_choice_en").assertIsOff()
        compose.onNodeWithTag("first_language_choice_de").assertIsOn()
        compose.onNodeWithText(text(R.string.first_language_choice_done)).performClick()

        assertEquals(setOf("uk", "de"), done)
    }

    @Test
    fun `long language list scrolls while the done button stays pinned`() {
        val languages = listOf(
            "uk", "en", "de", "fr", "es", "it",
            "pl", "cs", "sk", "bg", "ro", "hu"
        )
        var done: Set<String>? = null
        setContent(languages = languages, onDone = { done = it })

        val doneLabel = text(R.string.first_language_choice_done)
        compose.onNodeWithText(doneLabel).assertIsDisplayed()

        compose.onNodeWithTag("first_language_choice_hu")
            .performScrollTo()
            .assertIsDisplayed()
            .performClick()
        compose.onNodeWithTag("first_language_choice_hu").assertIsOff()

        compose.onNodeWithText(doneLabel).assertIsDisplayed().performClick()
        assertEquals(languages.toSet() - "hu", done)
    }
}
