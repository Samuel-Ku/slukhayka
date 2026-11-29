package com.slukhayka.audiobooks.ui.screens

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.slukhayka.audiobooks.App
import com.slukhayka.audiobooks.testing.EnglishChromeWalk
import com.slukhayka.audiobooks.ui.MainViewModel
import com.slukhayka.audiobooks.ui.theme.AudiobookTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The local recommendation path has no model-download card. Keep its current
 * controls localized in EN/PL and reject a return of the legacy model UI.
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "en-rUS", sdk = [36])
class RecommendationSettingsScreenEnglishChromeTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private val app = ApplicationProvider.getApplicationContext<App>()

    private fun setScreen() {
        val viewModel = MainViewModel(app)
        composeTestRule.setContent {
            AudiobookTheme(darkTheme = true) {
                Box(Modifier.width(411.dp).height(1200.dp)) {
                    RecommendationSettingsScreen(viewModel = viewModel, onBackClick = {})
                }
            }
        }
    }

    @Test
    fun recommendationSettingsSpeakEnglish() {
        setScreen()

        EnglishChromeWalk.assertNoCyrillic(composeTestRule, "recommendation settings")
        composeTestRule.onNodeWithText("Recommendation model").assertDoesNotExist()
        composeTestRule.onNodeWithText("Learn only on this device").assertExists()
        composeTestRule.onNodeWithText("Help improve the shared model").assertExists()
    }

    @Test
    @Config(qualifiers = "pl-rPL")
    fun recommendationSettingsSpeakPolish() {
        setScreen()

        EnglishChromeWalk.assertNoCyrillic(composeTestRule, "recommendation settings (pl)")
        composeTestRule.onNodeWithText("Model rekomendacji").assertDoesNotExist()
        composeTestRule.onNodeWithText("Ucz się tylko na tym urządzeniu").assertExists()
        composeTestRule.onNodeWithText("Pomóc ulepszać wspólny model").assertExists()
    }
}
