package com.slukhayka.audiobooks.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.slukhayka.audiobooks.App
import com.slukhayka.audiobooks.data.diagnostics.CrashConsent
import com.slukhayka.audiobooks.data.diagnostics.CrashConsentStore
import com.slukhayka.audiobooks.data.diagnostics.CrashReportSink
import com.slukhayka.audiobooks.data.diagnostics.CrashReporting
import com.slukhayka.audiobooks.data.privacy.PrivacyPrefs
import com.slukhayka.audiobooks.data.privacy.RouteMode
import com.slukhayka.audiobooks.ui.screens.NetworkPrivacyScreen
import com.slukhayka.audiobooks.ui.screens.WebSourceBrowserScreen
import com.slukhayka.audiobooks.ui.theme.AudiobookTheme
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * #1774 — «Довгі рядки не обрізаються після перекладу»: the Polish import
 * action is the longest of the three locales and shares its row with five
 * 48 dp toolbar buttons, so it is the one label a translation could push into
 * an ellipsis. Every other new string is a wrapping paragraph in a full-width
 * column.
 *
 * #1774 follow-up — the localized method-change notice and the four privacy
 * address verdicts are the longest *new* paragraphs: the notice shares a row
 * with its «Got it» button, and the relay-format sentence is the longest line
 * of the privacy sheet. Both are measured here in EN and PL, at a narrow phone
 * width, so a translation that no longer fits fails instead of silently
 * ellipsizing.
 *
 * The measure is Compose's own `GetTextLayoutResult` — the same visual fact
 * `LibraryTabsFitTest` pins — not a screenshot.
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "pl-rPL", sdk = [36])
class WebSourceBrowserLongCopyFitTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private val app = ApplicationProvider.getApplicationContext<App>()

    private fun setBrowserScreen(
        width: Dp,
        sourceId: String = "soundbooks",
        displayName: String = "Sound-Books"
    ) {
        val viewModel = MainViewModel(app)
        composeTestRule.setContent {
            AudiobookTheme(darkTheme = true) {
                Box(Modifier.width(width).height(900.dp)) {
                    WebSourceBrowserScreen(
                        viewModel = viewModel,
                        sourceId = sourceId,
                        homeUrl = "https://sound-books.net/",
                        displayName = displayName,
                        onClose = {}
                    )
                }
            }
        }
    }

    private fun setPrivacyScreen(width: Dp, prefs: PrivacyPrefs) {
        val viewModel = MainViewModel(app)
        viewModel.savePrivacyPrefs(prefs)
        val crashReporting = CrashReporting(FitConsentStore(), FitSink(), enabledForBuild = true)
        composeTestRule.setContent {
            AudiobookTheme(darkTheme = true) {
                Box(Modifier.width(width).height(900.dp)) {
                    NetworkPrivacyScreen(
                        viewModel = viewModel,
                        crashReporting = crashReporting,
                        onBackClick = {}
                    )
                }
            }
        }
    }

    private fun assertNoEllipsis(label: String) {
        val layouts = mutableListOf<TextLayoutResult>()
        composeTestRule
            .onNodeWithText(label, useUnmergedTree = true)
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        val layout = layouts.single()
        val ellipsizedLine = (0 until layout.lineCount).firstOrNull { layout.isLineEllipsized(it) }
        assertFalse(
            "«$label» еліпситься (line=$ellipsizedLine of ${layout.lineCount}, size=${layout.size})",
            ellipsizedLine != null
        )
    }

    @Test
    fun polishImportActionFitsOnAPhoneWidth() {
        setBrowserScreen(411.dp)
        assertNoEllipsis("Dodaj do biblioteki")
    }

    @Test
    fun polishImportActionFitsOnANarrowPhoneWidth() {
        setBrowserScreen(360.dp)
        assertNoEllipsis("Dodaj do biblioteki")
    }

    @Test
    fun polishMethodNoticeFitsOnANarrowPhoneWidth() {
        setBrowserScreen(360.dp, sourceId = "4read", displayName = "4read")
        assertNoEllipsis("Metoda 4read zmieniła się: do słuchania potrzebna jest przeglądarka.")
    }

    @Test
    @Config(qualifiers = "en-rUS")
    fun englishMethodNoticeFitsOnANarrowPhoneWidth() {
        setBrowserScreen(360.dp, sourceId = "4read", displayName = "4read")
        assertNoEllipsis("The 4read method has changed: listening now needs a browser.")
    }

    @Test
    fun polishRelayFormatErrorFitsOnANarrowPhoneWidth() {
        setPrivacyScreen(
            360.dp,
            PrivacyPrefs(routeMode = RouteMode.RELAY, proxyAddress = "relay.example.workers.dev")
        )
        assertNoEllipsis(
            "Błąd: Adres przekaźnika musi być pełnym linkiem https:// do workera — " +
                "na przykład https://slukhayka-relay.example.workers.dev"
        )
    }

    @Test
    @Config(qualifiers = "en-rUS")
    fun englishRelayFormatErrorFitsOnANarrowPhoneWidth() {
        setPrivacyScreen(
            360.dp,
            PrivacyPrefs(routeMode = RouteMode.RELAY, proxyAddress = "relay.example.workers.dev")
        )
        assertNoEllipsis(
            "Error: The relay address must be a full https:// worker link — " +
                "for example https://slukhayka-relay.example.workers.dev"
        )
    }
}

private class FitConsentStore : CrashConsentStore {
    override fun load() = CrashConsent.DENIED
    override fun save(consent: CrashConsent) = Unit
}

private class FitSink : CrashReportSink {
    override fun setCollectionEnabled(enabled: Boolean) = Unit
    override fun checkForUnsentReports(onResult: (Boolean) -> Unit) = onResult(false)
    override fun sendUnsentReports() = Unit
    override fun deleteUnsentReports() = Unit
}
