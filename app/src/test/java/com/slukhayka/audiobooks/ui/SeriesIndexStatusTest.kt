package com.slukhayka.audiobooks.ui

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import com.slukhayka.audiobooks.R
import com.slukhayka.audiobooks.data.catalog.CatalogSeries
import com.slukhayka.audiobooks.ui.screens.SeriesIndexContent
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
class SeriesIndexStatusTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun loadingErrorAndRetainedRowsHaveDistinctSemanticsAndRetry() {
        var loading by mutableStateOf(true)
        var failed by mutableStateOf(false)
        var rows by mutableStateOf(emptyList<CatalogSeries>())
        var retries = 0
        compose.setContent {
            AudiobookTheme {
                SeriesIndexContent(rows, {}, isLoading = loading, failed = failed, onRetry = { retries++ })
            }
        }
        val context = ApplicationProvider.getApplicationContext<Context>()
        val index = compose.onNodeWithTag("series_index_screen")
        val emptyLabel = context.getString(R.string.series_index_empty)
        compose.onNodeWithText(emptyLabel).assertDoesNotExist()
        val pending = index.fetchSemanticsNode().config
        assertEquals(context.getString(R.string.secondary_loading), pending[SemanticsProperties.StateDescription])
        assertEquals(ProgressBarRangeInfo.Indeterminate, pending[SemanticsProperties.ProgressBarRangeInfo])
        assertTrue(pending.getOrNull(SemanticsActions.CustomActions).isNullOrEmpty())
        compose.runOnIdle { loading = false; failed = true }
        compose.onNodeWithText(emptyLabel).assertDoesNotExist()
        val error = index.fetchSemanticsNode().config
        assertEquals(context.getString(R.string.secondary_state_error), error[SemanticsProperties.StateDescription])
        val retry = error[SemanticsActions.CustomActions].single()
        assertEquals(context.getString(R.string.home_search_retry), retry.label)
        compose.runOnIdle { assertTrue(retry.action()); assertEquals(1, retries) }
        compose.runOnIdle { loading = false; failed = false }
        compose.onNodeWithText(emptyLabel).assertExists()
        assertEquals(null, index.fetchSemanticsNode().config.getOrNull(SemanticsProperties.StateDescription))
        compose.runOnIdle {
            rows = listOf(CatalogSeries("Збережений цикл", "https://example.com/cycle", null))
            loading = true
            failed = false
        }
        compose.onNodeWithText("Збережений цикл").assertIsDisplayed()
        assertEquals(ProgressBarRangeInfo.Indeterminate,
            index.fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo])
    }
}
