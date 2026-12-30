package com.slukhayka.audiobooks.ui

import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.test.core.app.ApplicationProvider
import com.slukhayka.audiobooks.R
import com.slukhayka.audiobooks.data.source.GlobalSearchResult
import com.slukhayka.audiobooks.ui.screens.DiscoveryCollectionBook
import com.slukhayka.audiobooks.ui.screens.DiscoveryCollectionEdition
import com.slukhayka.audiobooks.ui.screens.DiscoveryCollectionScreen
import com.slukhayka.audiobooks.ui.theme.AudiobookTheme
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class, qualifiers = "pl-rPL-w320dp-h1000dp", sdk = [36])
class CollectionButtonCaptionFitTest {
    @get:Rule val rule = createComposeRule()
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Before @After fun clearPreference() {
        context.getSharedPreferences("catalog_overview", Context.MODE_PRIVATE)
            .edit().remove("hide_finished").commit()
    }

    private fun showCollection(fontScale: Float) {
        context.getSharedPreferences("catalog_overview", Context.MODE_PRIVATE)
            .edit().putBoolean("hide_finished", true).commit()
        val known = DiscoveryCollectionBook(
            GlobalSearchResult(title = "Znana książka", author = "Autor", mergeKey = "known", sources = emptyList()),
            editions = listOf(DiscoveryCollectionEdition("known-uk", "uk", 3600L)),
        )
        val unknown = DiscoveryCollectionBook(
            GlobalSearchResult(title = "Nieznana książka", author = "Autor", mergeKey = "unknown", sources = emptyList()),
        )
        rule.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale)) {
                AudiobookTheme(darkTheme = false) {
                    Box(Modifier.fillMaxSize()) {
                        DiscoveryCollectionScreen(title = "Kolekcja", books = listOf(known, unknown),
                            onBackClick = {}, onBookClick = {}, onSearchAll = {})
                    }
                }
            }
        }
    }

    private fun assertCaptionFits(label: String) {
        val layouts = mutableListOf<TextLayoutResult>()
        val caption = rule.onNodeWithText(label, useUnmergedTree = true)
        caption.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        val layout = layouts.single()
        val visibleBounds = caption.fetchSemanticsNode().boundsInRoot
        assertTrue("Full caption width must be visible without scrolling: $label",
            layout.size.width <= visibleBounds.width + 1f)
        assertTrue("Full caption height must be visible without scrolling: $label",
            layout.size.height <= visibleBounds.height + 1f)
        assertEquals("Full caption must remain available", label, layout.layoutInput.text.text)
        assertEquals("Button caption must stay on one line: $label", 1, layout.lineCount)
        val paintedLeft = layout.getLineLeft(0)
        val paintedRight = layout.getLineRight(0)
        val paintedBottom = layout.getLineBottom(0)
        val geometry = "$label: painted=[$paintedLeft,$paintedRight,$paintedBottom], " +
            "layout=${layout.size}, visible=$visibleBounds"
        assertTrue("Painted caption must fit horizontally: $geometry",
            paintedLeft >= -1f && paintedRight <= visibleBounds.width + 1f)
        assertTrue("Painted caption must fit vertically: $geometry",
            paintedBottom <= visibleBounds.height + 1f)
        assertFalse("Caption must not exceed its line limit: $geometry", layout.multiParagraph.didExceedMaxLines)
        assertFalse("Button caption must not ellipsize: $label", layout.isLineEllipsized(0))
    }

    private fun checkGlobalSearch(fontScale: Float) {
        showCollection(fontScale)
        rule.onNodeWithTag("collection_filter_reset").assertExists()
        assertCaptionFits(context.getString(R.string.collection1826_filters_count, 1))
        assertCaptionFits(context.getString(R.string.collection1826_search_all))
    }

    private fun checkUnknownCount(fontScale: Float) {
        showCollection(fontScale)
        rule.onNodeWithTag("discovery_collection_filters").performClick()
        rule.onNodeWithTag("collection_filter_language_uk").performScrollTo().performClick()
        rule.onNodeWithTag("collection_filter_done").performClick()
        assertCaptionFits(context.getString(R.string.collection1826_show_unknown, 1))
    }

    @Test fun polishGlobalSearchAt130Percent() = checkGlobalSearch(1.3f)
    @Test fun polishGlobalSearchAt200Percent() = checkGlobalSearch(2f)
    @Test fun polishUnknownCountAt130Percent() = checkUnknownCount(1.3f)
    @Test fun polishUnknownCountAt200Percent() = checkUnknownCount(2f)
}
