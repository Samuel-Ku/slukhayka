package com.slukhayka.audiobooks.ui

import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.slukhayka.audiobooks.R
import com.slukhayka.audiobooks.data.db.TriageRow
import com.slukhayka.audiobooks.data.entries.ImportedEntriesLoader
import com.slukhayka.audiobooks.ui.screens.importedEntriesStatus
import com.slukhayka.audiobooks.ui.theme.AudiobookTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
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
                Box(Modifier.testTag("imported").importedEntriesStatus(state) { retries++ }) { Text(emptyLabel) }
            }
        }
        val target = compose.onNodeWithTag("imported")
        for (pending in listOf(ImportedEntriesLoader.State.NotLoaded, ImportedEntriesLoader.State.Loading(emptyList()))) {
            compose.runOnIdle { state = pending }
            val config = target.fetchSemanticsNode().config
            assertEquals(context.getString(R.string.secondary_loading), config[SemanticsProperties.StateDescription])
            assertEquals(ProgressBarRangeInfo.Indeterminate, config[SemanticsProperties.ProgressBarRangeInfo])
            assertTrue(config.getOrNull(SemanticsActions.CustomActions).isNullOrEmpty())
            compose.onNodeWithText(emptyLabel).assertDoesNotExist()
        }
        compose.runOnIdle { state = ImportedEntriesLoader.State.Failed(emptyList(), IllegalStateException("read failed")) }
        val failed = target.fetchSemanticsNode().config
        assertEquals(context.getString(R.string.secondary_state_error), failed[SemanticsProperties.StateDescription])
        compose.onNodeWithText(emptyLabel).assertDoesNotExist()
        val action = failed[SemanticsActions.CustomActions].single()
        assertEquals(context.getString(R.string.home_search_retry), action.label)
        compose.runOnIdle { assertTrue(action.action()); assertEquals(1, retries) }
        compose.runOnIdle { state = ImportedEntriesLoader.State.Ready(emptyList()) }
        compose.onNodeWithText(emptyLabel).assertExists()
        val ready = target.fetchSemanticsNode().config
        assertTrue(ready.getOrNull(SemanticsActions.CustomActions).isNullOrEmpty())
        assertEquals(null, ready.getOrNull(SemanticsProperties.StateDescription))
        assertEquals(null, ready.getOrNull(SemanticsProperties.ProgressBarRangeInfo))
    }

    @Test
    fun refreshingOrFailedQueueKeepsPreviousRowsAndTheirActionsAccessible() {
        val rows = listOf(TriageRow("book", "Збережена книга"))
        var state by mutableStateOf<ImportedEntriesLoader.State>(ImportedEntriesLoader.State.Loading(rows))
        var confirmations = 0
        var retries = 0
        compose.setContent {
            AudiobookTheme {
                Column(Modifier.testTag("imported").importedEntriesStatus(state) { retries++ }) {
                    Text(rows.single().title)
                    TextButton(onClick = { confirmations++ }, modifier = Modifier.testTag("confirm")) { Text("Підтвердити") }
                }
            }
        }
        val target = compose.onNodeWithTag("imported")
        for (current in listOf(ImportedEntriesLoader.State.Loading(rows),
            ImportedEntriesLoader.State.Failed(rows, IllegalStateException("read failed")))) {
            compose.runOnIdle { state = current }
            compose.onNodeWithText(rows.single().title).assertIsDisplayed()
            compose.onNodeWithTag("confirm").performClick()
        }
        compose.runOnIdle { assertEquals(2, confirmations) }
        val retry = target.fetchSemanticsNode().config[SemanticsActions.CustomActions].single()
        compose.runOnIdle { assertTrue(retry.action()); assertEquals(1, retries) }
        compose.runOnIdle { state = ImportedEntriesLoader.State.Ready(rows) }
        assertTrue(target.fetchSemanticsNode().config.getOrNull(SemanticsActions.CustomActions).isNullOrEmpty())
    }
}
