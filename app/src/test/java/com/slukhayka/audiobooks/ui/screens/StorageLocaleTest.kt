package com.slukhayka.audiobooks.ui.screens

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import com.slukhayka.audiobooks.data.downloads.DownloadQueueItem
import com.slukhayka.audiobooks.data.downloads.DownloadQueueStatus
import com.slukhayka.audiobooks.ui.theme.AudiobookTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * #1808 / #1870 — «Завантаження та памʼять» and its two destructive dialogs speak the
 * listener's App Locale: sizes use the locale's own unit glyph and decimal
 * separator, and neither the storage screen nor a confirmation sentence leaks
 * a Cyrillic character into EN or PL.
 *
 * The Ukrainian wording is pinned by [com.slukhayka.audiobooks.ui.library.FormatTest]
 * and the existing UA render runs, so this class proves the other two
 * languages rather than re-pinning the default.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "en-rUS-w411dp-h891dp")
class StorageLocaleTest {

    @get:Rule
    val compose = createComposeRule()

    private val cyrillic = Regex("\\p{IsCyrillic}")

    private val occupiedBytes = 2_469_396_397L // ≈ 2.3 GiB
    private val freeBytes = 8L * 1024 * 1024 * 1024

    private fun storagePane(delete: Boolean = false) {
        compose.setContent {
            AudiobookTheme(darkTheme = true) {
                Box(modifier = Modifier.width(400.dp).height(900.dp)) {
                    StorageDestinationPane(
                        occupiedBytes = occupiedBytes,
                        freeBytes = freeBytes,
                        localCopyBytes = 350L * 1024 * 1024,
                        hasLocalBooks = false,
                        showDelete = delete,
                        bookCount = 5,
                        bytes = occupiedBytes,
                        onRescan = {},
                        onDeleteConfirmed = {}
                    )
                }
            }
        }
    }

    private fun downloadManager() {
        compose.setContent {
            AudiobookTheme(darkTheme = true) {
                Box(modifier = Modifier.width(400.dp).height(900.dp)) {
                    DownloadManagerPane(
                        items = listOf(
                            DownloadQueueItem(
                                bookId = "done1",
                                title = "A book",
                                author = "An author",
                                status = DownloadQueueStatus.DONE,
                                downloadedChapters = 10,
                                totalChapters = 10,
                                progress = 1f,
                                bytesOnDisk = occupiedBytes
                            ),
                            DownloadQueueItem(
                                bookId = "done2",
                                title = "Another book",
                                author = "Another author",
                                status = DownloadQueueStatus.DONE,
                                downloadedChapters = 10,
                                totalChapters = 10,
                                progress = 1f,
                                bytesOnDisk = 350L * 1024 * 1024
                            )
                        ),
                        occupiedBytes = occupiedBytes,
                        freeBytes = freeBytes,
                        hasLocalBooks = false,
                        showDelete = false,
                        bookCount = 0,
                        bytes = 0L,
                        onPause = {},
                        onContinue = {},
                        onCancel = {},
                        onRemove = {},
                        onRemoveCompleted = {},
                        onRescan = {},
                        onDeleteAllConfirmed = {}
                    )
                }
            }
        }
    }

    private fun assertNoCyrillic() {
        val texts = compose.onAllNodes(
            SemanticsMatcher.keyIsDefined(SemanticsProperties.Text),
            useUnmergedTree = true
        ).fetchSemanticsNodes().flatMap { node ->
            node.config[SemanticsProperties.Text].map { it.text }
        }
        val descriptions = compose.onAllNodes(
            SemanticsMatcher.keyIsDefined(SemanticsProperties.ContentDescription),
            useUnmergedTree = true
        ).fetchSemanticsNodes().flatMap { node ->
            node.config[SemanticsProperties.ContentDescription]
        }
        val leaks = (texts + descriptions).filter(cyrillic::containsMatchIn)
        assertTrue("Cyrillic text leaked into the rendered surface or accessible names: $leaks", leaks.isEmpty())
    }

    private fun openClearCacheDialog() {
        compose.onNodeWithTag("clear_cache_button")
            .performScrollTo()
            .performClick()
        compose.onNodeWithTag("clear_cache_dialog").assertIsDisplayed()
    }

    @Test
    fun `english storage surface reads GB with a period and no cyrillic`() {
        storagePane()
        compose.onNodeWithText("2.3 GB").assertIsDisplayed()
        compose.onNodeWithText("8.0 GB").assertIsDisplayed()
        compose.onNodeWithText("Downloads").assertIsDisplayed()
        compose.onNodeWithText("Free").assertIsDisplayed()
        compose.onNodeWithText("Local copies").assertIsDisplayed()
        compose.onNodeWithTag("storage_local_copies_value").assertTextEquals("350 MB")
        assertNoCyrillic()
    }

    @Test
    @Config(qualifiers = "pl-rPL-w411dp-h891dp")
    fun `polish storage surface reads GB with a decimal comma and no cyrillic`() {
        storagePane()
        compose.onNodeWithText("2,3 GB").assertIsDisplayed()
        compose.onNodeWithText("8,0 GB").assertIsDisplayed()
        compose.onNodeWithText("Pobrania").assertIsDisplayed()
        compose.onNodeWithText("Wolne").assertIsDisplayed()
        compose.onNodeWithText("Lokalne kopie").assertIsDisplayed()
        compose.onNodeWithTag("storage_local_copies_value").assertTextEquals("350 MB")
        assertNoCyrillic()
    }

    @Test
    fun `english clear-cache dialog is a complete localized sentence`() {
        storagePane(delete = true)
        openClearCacheDialog()
        compose.onNodeWithText(
            "Delete 5 downloaded books, 2.3 GB? Books stay in the library — " +
                "you will have to download them again. Local copies stay."
        ).assertIsDisplayed()
        assertNoCyrillic()
    }

    @Test
    @Config(qualifiers = "pl-rPL-w411dp-h891dp")
    fun `polish clear-cache dialog is a complete localized sentence`() {
        storagePane(delete = true)
        openClearCacheDialog()
        compose.onNodeWithText(
            "Usunąć 5 pobranych książek, 2,3 GB? Książki pozostaną w bibliotece — " +
                "trzeba będzie pobrać je ponownie. Lokalne kopie pozostaną."
        ).assertIsDisplayed()
        assertNoCyrillic()
    }

    @Test
    fun `english download manager localizes the queue row and remove-completed dialog`() {
        downloadManager()
        compose.onNodeWithText("Next chapter over Wi‑Fi").assertIsDisplayed()
        compose.onNodeWithTag("download_queue_detail_done1")
            .assertTextEquals("2.3 GB · 10 of 10 chapters")
        compose.onNodeWithTag("remove_completed_button").performClick()
        compose.onNodeWithTag("remove_completed_dialog").assertIsDisplayed()
        compose.onNodeWithText(
            "Remove 2 completed downloads? Downloaded files will be deleted from the device."
        ).assertIsDisplayed()
        assertNoCyrillic()
    }

    @Test
    @Config(qualifiers = "pl-rPL-w411dp-h891dp")
    fun `polish download manager localizes the queue row and remove-completed dialog`() {
        downloadManager()
        compose.onNodeWithText("Następny rozdział przez Wi‑Fi").assertIsDisplayed()
        compose.onNodeWithTag("download_queue_detail_done1")
            .assertTextEquals("2,3 GB · 10 z 10 rozdziałów")
        compose.onNodeWithTag("remove_completed_button").performClick()
        compose.onNodeWithTag("remove_completed_dialog").assertIsDisplayed()
        compose.onNodeWithText(
            "Usunąć 2 ukończone pobrania? Pobrane pliki zostaną usunięte z urządzenia."
        ).assertIsDisplayed()
        assertNoCyrillic()
    }
}
