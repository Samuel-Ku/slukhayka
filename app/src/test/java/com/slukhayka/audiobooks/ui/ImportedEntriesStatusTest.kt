package com.slukhayka.audiobooks.ui

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.slukhayka.audiobooks.R
import com.slukhayka.audiobooks.data.db.TriageRow
import com.slukhayka.audiobooks.data.entries.ImportedEntriesLoader
import com.slukhayka.audiobooks.ui.screens.ImportedEntriesStatus
import com.slukhayka.audiobooks.ui.theme.AudiobookTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ImportedEntriesStatusTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun pendingAndFailureNeverAnnounceSuccessfulEmptyAndRetryDisappearsAfterSuccess() {
        var state by mutableStateOf<ImportedEntriesLoader.State>(ImportedEntriesLoader.State.NotLoaded)
        var retries = 0
        val context = ApplicationProvider.getApplicationContext<Context>()
        val emptyLabel = context.getString(R.string.lib_imported_empty_title)
        compose.setContent {
            AudiobookTheme {
                ImportedEntriesStatus(state, onRetry = { retries++ }) { Text(emptyLabel) }
            }
        }
        val loading = compose.onNodeWithTag("library_imported_loading")
        val retry = compose.onNodeWithTag("library_imported_retry")
        for (pending in listOf(ImportedEntriesLoader.State.NotLoaded, ImportedEntriesLoader.State.Loading(emptyList()))) {
            compose.runOnIdle { state = pending }
            loading.assertIsDisplayed()
            retry.assertDoesNotExist()
            compose.onNodeWithText(emptyLabel).assertDoesNotExist()
        }
        compose.runOnIdle { state = ImportedEntriesLoader.State.Failed(emptyList(), IllegalStateException("read failed")) }
        loading.assertDoesNotExist()
        compose.onNodeWithText(context.getString(R.string.secondary_state_error)).assertIsDisplayed()
        compose.onNodeWithText(emptyLabel).assertDoesNotExist()
        retry.assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(1, retries) }
        compose.runOnIdle { state = ImportedEntriesLoader.State.Ready(emptyList()) }
        compose.onNodeWithText(emptyLabel).assertIsDisplayed()
        retry.assertDoesNotExist()
        loading.assertDoesNotExist()
    }

    @Test
    fun refreshingOrFailedQueueKeepsPreviousRowsAndTheirActionsAccessible() {
        val rows = listOf(TriageRow("book", "Збережена книга"))
        var state by mutableStateOf<ImportedEntriesLoader.State>(ImportedEntriesLoader.State.Loading(rows))
        var confirmations = 0
        var retries = 0
        compose.setContent {
            AudiobookTheme {
                Column {
                    ImportedEntriesStatus(state, onRetry = { retries++ })
                    Text(rows.single().title)
                    TextButton(onClick = { confirmations++ }, modifier = Modifier.testTag("confirm")) { Text("Підтвердити") }
                }
            }
        }
        for (current in listOf(ImportedEntriesLoader.State.Loading(rows),
            ImportedEntriesLoader.State.Failed(rows, IllegalStateException("read failed")))) {
            compose.runOnIdle { state = current }
            compose.onNodeWithText(rows.single().title).assertIsDisplayed()
            compose.onNodeWithTag("confirm").performClick()
        }
        compose.runOnIdle { assertEquals(2, confirmations) }
        val retry = compose.onNodeWithTag("library_imported_retry")
        retry.assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(1, retries) }
        compose.runOnIdle { state = ImportedEntriesLoader.State.Ready(rows) }
        retry.assertDoesNotExist()
        compose.onNodeWithText(rows.single().title).assertIsDisplayed()
    }
}
