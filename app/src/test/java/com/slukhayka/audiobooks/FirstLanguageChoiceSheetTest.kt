package com.slukhayka.audiobooks

import android.content.Context
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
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
 * content is offered (checked by default), and both actions answer terminally.
 * The extracted [FirstLanguageChoiceContent] is the seam — no ModalBottomSheet
 * window is hosted (the LibraryFilterSheet pattern).
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class, sdk = [36])
class FirstLanguageChoiceSheetTest {

    @get:Rule
    val compose = createComposeRule()

    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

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

        compose.onNodeWithText("Якими мовами показувати книжки?").assertExists()
        compose.onNodeWithTag("first_language_choice_uk").assertExists()
        compose.onNodeWithTag("first_language_choice_en").assertExists()
        compose.onNodeWithTag("first_language_choice_de").assertExists()
        compose.onNodeWithText("Лише українські").assertExists()
        compose.onNodeWithText("Усі").assertExists()
        compose.onNodeWithText("Готово").assertExists()
    }

    @Test
    fun `Uusi action answers with the empty selection`() {
        var done: Set<String>? = null
        setContent(onDone = { done = it })

        compose.onNodeWithText("Усі").performClick()

        assertEquals(emptySet<String>(), done)
    }

    @Test
    fun `Ukrainian only action is wired`() {
        var ukOnly = false
        setContent(onUkrainianOnly = { ukOnly = true })

        compose.onNodeWithText("Лише українські").performClick()

        assertTrue(ukOnly)
    }

    @Test
    fun `everything left on means Uusi - the empty selection`() {
        var done: Set<String>? = null
        setContent(onDone = { done = it })

        compose.onNodeWithText("Готово").performClick()

        // «Усі» is carried as the empty selection, so a language that gains
        // content later appears without asking again.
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
        compose.onNodeWithTag("first_language_choice_en").assertIsOn()

        compose.onNodeWithText(english).performClick()
        compose.onNodeWithText("Готово").performClick()

        assertEquals(setOf("uk", "de"), done)
    }

    @Test
    fun `unchecking the other languages narrows to the one left`() {
        var done: Set<String>? = null
        setContent(languages = listOf("uk", "en", "de"), onDone = { done = it })

        compose.onNodeWithTag("first_language_choice_uk").performClick()
        compose.onNodeWithTag("first_language_choice_en").performClick()
        compose.onNodeWithText("Готово").performClick()

        assertEquals(setOf("de"), done)
    }
}
