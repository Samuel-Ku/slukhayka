package com.slukhayka.audiobooks.ui.snapshots

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.test.core.app.ApplicationProvider
import com.github.takahirom.roborazzi.RobolectricDeviceQualifiers
import com.github.takahirom.roborazzi.captureRoboImage
import com.slukhayka.audiobooks.App
import com.slukhayka.audiobooks.R
import com.slukhayka.audiobooks.data.downloads.DownloadQueueItem
import com.slukhayka.audiobooks.data.downloads.DownloadQueueStatus
import com.slukhayka.audiobooks.ui.MainViewModel
import com.slukhayka.audiobooks.ui.screens.AppLocaleScreen
import com.slukhayka.audiobooks.ui.screens.ContentLanguageScreen
import com.slukhayka.audiobooks.ui.screens.DownloadManagerPane
import com.slukhayka.audiobooks.ui.screens.NetworkPrivacyScreen
import com.slukhayka.audiobooks.ui.screens.RecommendationSettingsScreen
import com.slukhayka.audiobooks.ui.screens.SettingsDestination
import com.slukhayka.audiobooks.ui.screens.SettingsDestinationScaffold
import com.slukhayka.audiobooks.ui.screens.SourceAudioRefusalScreen
import com.slukhayka.audiobooks.ui.screens.WebSourceBrowserScreen
import com.slukhayka.audiobooks.ui.theme.AudiobookTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Full destinations for gallery states 25–32, including their own navigation. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "uk-rUA-" + RobolectricDeviceQualifiers.Pixel8, sdk = [36])
class SettingsRoutesSnapshotTest {
    @get:Rule val compose = createComposeRule()

    private val app get() = ApplicationProvider.getApplicationContext<App>()

    private fun show(screen: @Composable () -> Unit) {
        compose.setContent {
            AudiobookTheme(darkTheme = true) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    screen()
                }
            }
        }
    }

    @Test
    fun appLocaleShowsBothRowsOfOptions() {
        show { AppLocaleScreen(localePrefs = app.appLocalePrefs, onApply = {}, onBackClick = {}) }
        compose.onNodeWithTag("app_locale_system_option").assertIsDisplayed()
        compose.onNodeWithTag("app_locale_polish_option").assertIsDisplayed()
        compose.onRoot().captureRoboImage("src/test/snapshots/settings_app_locale.png")
    }

    @Test
    fun contentLanguagesShowAnExplicitSelection() {
        val prefs = app.contentLanguagePrefs
        prefs.setLanguages(setOf("uk", "pl"))
        show {
            ContentLanguageScreen(
                prefs = prefs,
                availableLanguages = listOf("uk", "pl", "en"),
                onBackClick = {}
            )
        }
        compose.onNodeWithTag("content_language_pl_checkbox").assertIsDisplayed().assertIsOn()
        compose.onRoot().captureRoboImage("src/test/snapshots/settings_content_languages.png")
    }

    @Test
    fun recommendationSettingsShowLocalAndSharedChoices() {
        val viewModel = MainViewModel(app)
        show { RecommendationSettingsScreen(viewModel = viewModel, onBackClick = {}) }
        compose.onNodeWithTag("recommendations_local_switch").assertIsDisplayed()
        compose.onNodeWithTag("recommendations_shared_switch").assertIsDisplayed()
        compose.onRoot().captureRoboImage("src/test/snapshots/settings_recommendations.png")
    }

    @Test
    fun networkPrivacyShowsConnectionChoices() {
        val viewModel = MainViewModel(app)
        show {
            NetworkPrivacyScreen(viewModel = viewModel, crashReporting = app.crashReporting, onBackClick = {})
        }
        compose.onNodeWithTag("privacy_route_direct").assertIsDisplayed()
        compose.onRoot().captureRoboImage("src/test/snapshots/settings_network_privacy.png")
    }

    // Use the shipped destination and pane with fixed byte counts. The real
    // ViewModel reads the worker's free disk space on every refresh.
    private fun showDownloads(items: List<DownloadQueueItem>, localBytes: Long = 0L) {
        val occupied = items.sumOf { it.bytesOnDisk }
        show {
            SettingsDestinationScaffold(destination = SettingsDestination.Storage, onBackClick = {}) { padding ->
                DownloadManagerPane(
                    items = items,
                    occupiedBytes = occupied,
                    freeBytes = 42_600_000_000L,
                    localCopyBytes = localBytes,
                    hasLocalBooks = localBytes > 0L,
                    showDelete = occupied > 0L,
                    bookCount = items.count { it.status == DownloadQueueStatus.DONE },
                    bytes = occupied,
                    onPause = {},
                    onContinue = {},
                    onCancel = {},
                    onRemove = {},
                    onRemoveCompleted = {},
                    onRescan = {},
                    onDeleteAllConfirmed = {},
                    modifier = Modifier.fillMaxSize().padding(padding)
                )
            }
        }
        compose.onNodeWithTag(SettingsDestination.Storage.headingTag).assertIsDisplayed()
    }

    @Test
    fun downloadsPresentTransportAndStorageTogether() {
        showDownloads(
            listOf(
                DownloadQueueItem(
                    bookId = "shadows",
                    title = "Тіні забутих предків",
                    author = "Михайло Коцюбинський",
                    status = DownloadQueueStatus.DOWNLOADING,
                    downloadedChapters = 7,
                    totalChapters = 20,
                    progress = 0.35f,
                    bytesOnDisk = 412L * 1024 * 1024
                )
            )
        )
        compose.onNodeWithTag("download_pause_shadows").assertIsDisplayed()
        compose.onNodeWithTag("storage_device_heading").assertIsDisplayed()
        compose.onRoot().captureRoboImage("src/test/snapshots/settings_downloads.png")
    }

    @Test
    fun storageWithOnlyLocalCopiesOffersRescanAndNoDownloadDeletion() {
        showDownloads(emptyList(), localBytes = 512L * 1024 * 1024)
        compose.onNodeWithTag("storage_local_copies_row").assertIsDisplayed()
        compose.onNodeWithTag("rescan_folders_button").assertIsDisplayed()
        compose.onNodeWithTag("clear_cache_button").assertDoesNotExist()
        compose.onRoot().captureRoboImage("src/test/snapshots/settings_storage_local.png")
    }

    @Test
    fun sourceAudioShowsLocalRulesWithoutPublishing() {
        show {
            SourceAudioRefusalScreen(
                prefs = app.sourceAudioRefusal,
                sharedStore = null,
                uidProvider = { null },
                onBackClick = {}
            )
        }
        compose.onNodeWithTag("source_audio_refusal_screen").assertIsDisplayed()
        compose.onRoot().captureRoboImage("src/test/snapshots/settings_source_audio.png")
    }

    @Test
    fun browserShowsRouteFailureWithoutAWebViewProxy() {
        val viewModel = MainViewModel(app)
        // Robolectric lacks PROXY_OVERRIDE. Pin the native recovery screen and
        // never navigate to third-party content or capture a live web page.
        show {
            WebSourceBrowserScreen(
                viewModel = viewModel,
                sourceId = "soundbooks",
                homeUrl = "https://sound-books.net/",
                displayName = "Sound-Books",
                onClose = {}
            )
        }
        compose.onNodeWithTag("web_source_browser").assertIsDisplayed()
        compose.onNodeWithText(app.getString(R.string.browser_route_prepare_failed)).assertIsDisplayed()
        compose.onRoot().captureRoboImage("src/test/snapshots/web_source_browser_route_failure.png")
    }
}
