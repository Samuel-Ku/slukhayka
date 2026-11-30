package com.slukhayka.audiobooks.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.slukhayka.audiobooks.data.db.GenreFacetOption
import com.slukhayka.audiobooks.ui.components.RestoreFocusAfterModal
import com.slukhayka.audiobooks.ui.icons.PaperInkIconSizes
import com.slukhayka.audiobooks.ui.screens.HomeModalUnderlay
import com.slukhayka.audiobooks.ui.screens.WorkFeedFilterSheet
import com.slukhayka.audiobooks.ui.screens.WorkFeedFilters
import com.slukhayka.audiobooks.ui.theme.AudiobookTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class WorkFeedFilterAccessibilityTest {

    @get:Rule
    val compose = createComposeRule()

    @Test
    fun filterSheetHidesTheWholeHomeUnderlayAndRestoresTheExactTrigger() {
        compose.setContent {
            AudiobookTheme(darkTheme = true) {
                var visible by remember { mutableStateOf(false) }
                val trigger = remember { FocusRequester() }

                RestoreFocusAfterModal(
                    modalVisible = visible,
                    returnFocusRequester = trigger
                )
                HomeModalUnderlay(modalVisible = visible) {
                    Column {
                        Box(Modifier.semantics { contentDescription = "Home body" })
                        WorkFeedFilters(
                            selectedGenreIds = emptySet(),
                            sortByTitle = false,
                            genres = genres,
                            onGenresChange = {},
                            onSortChange = {},
                            onOpenFilters = { visible = true },
                            filterTriggerModifier = Modifier.focusRequester(trigger)
                        )
                        Box(Modifier.semantics { contentDescription = "Home snackbar" })
                    }
                }
                if (visible) {
                    WorkFeedFilterSheet(
                        selectedGenreIds = emptySet(),
                        genres = genres,
                        onGenresChange = {},
                        onDismiss = { visible = false }
                    )
                }
            }
        }

        compose.onNodeWithTag("feed_filters").performClick()
        compose.onNodeWithTag("home_modal_underlay", useUnmergedTree = true)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.HideFromAccessibility, Unit))
        compose.onNodeWithTag("work_feed_filter_heading", useUnmergedTree = true)
            .assertIsFocused()
        compose.onAllNodes(
            SemanticsMatcher.keyIsDefined(SemanticsProperties.PaneTitle),
            useUnmergedTree = true
        ).assertCountEquals(1)
        compose.onNodeWithTag("work_feed_filter_sheet", useUnmergedTree = true)
            .assert(
                SemanticsMatcher.expectValue(
                    SemanticsProperties.PaneTitle,
                    "Фільтри каталогу"
                )
            )
        // #831 AC6 — «Походження» is a section HEADING for a screen reader,
        // not just bold text: a listener navigating by headings must land on
        // it, exactly as they land on «Жанри».
        compose.onNodeWithText("Походження", useUnmergedTree = true)
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))

        compose.onNodeWithText("Готово").performClick()
        compose.onNodeWithTag("feed_filters").assertIsFocused()
    }

    @Test
    fun filterSheetControlsRemainReachableAtTwoHundredPercentFontScale() {
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density.density, fontScale = 2f)
            ) {
                AudiobookTheme(darkTheme = true) {
                    Column {
                        WorkFeedFilters(
                            selectedGenreIds = setOf("fantasy"),
                            sortByTitle = false,
                            genres = genres,
                            onGenresChange = {},
                            onSortChange = {},
                            onOpenFilters = {}
                        )
                        WorkFeedFilterSheet(
                            selectedGenreIds = setOf("fantasy"),
                            genres = genres,
                            onGenresChange = {},
                            onDismiss = {}
                        )
                    }
                }
            }
        }

        compose.onNodeWithTag("feed_sort").assertHeightIsAtLeast(24.dp)
        compose.onNodeWithTag("feed_filters").assertHeightIsAtLeast(24.dp)
        listOf("feed_genre_all", "feed_genre_fantasy", "feed_genre_detective").forEach { tag ->
            compose.onNodeWithTag(tag)
                .assertIsDisplayed()
                .assertHeightIsAtLeast(24.dp)
        }
        compose.onNodeWithTag("feed_filter_reset")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(24.dp)
        compose.onNodeWithTag("feed_filter_done")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(24.dp)
        // #831 AC6 — the origin control belongs to the same contract: it is a
        // real target at 200% font scale, not a shrunken row that merely fits.
        compose.onNodeWithTag("feed_origin_only_shared")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(24.dp)
    }

    @Test
    fun languageFilterShowsGlyphAndCodeAndAnnouncesFullName() {
        compose.setContent {
            AudiobookTheme(darkTheme = true) {
                Box(Modifier.width(320.dp)) {
                    WorkFeedFilters(
                        selectedGenreIds = setOf("fantasy"), sortByTitle = true,
                        genres = genres, onGenresChange = {}, onSortChange = {},
                        contentLanguages = setOf("uk")
                    )
                }
            }
        }
        compose.onNodeWithTag("feed_language")
            .assertContentDescriptionEquals("Мова: Українська")
            .assertHeightIsAtLeast(24.dp)
        compose.onNodeWithTag("feed_language_symbol", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("feed_language_code", useUnmergedTree = true)
            .assertTextEquals("UA")
    }

    @Test
    fun languageChipSourceHasNoEmojiLiteral() {
        val source = java.io.File(
            "src/main/java/com/slukhayka/audiobooks/ui/screens/ContentLanguageChip.kt"
        ).readText()
        listOf("\uD83C\uDDFA\uD83C\uDDE6", "\uD83C\uDDEC\uD83C\uDDE7", "\uD83C\uDF10").forEach {
            assertFalse("emoji must not return to the language chip: $it", source.contains(it))
        }
    }

    // #1773 AC-3: the glyph takes its size from the app's icon scale and is a
    // fixed dp square, so a 200% system font scale must not grow it (the old
    // emoji was sized by a dp→sp conversion and grew with the reader's font).
    @Test
    fun languageChipGlyphComesFromTheIconScale() {
        composeLanguageChip(fontScale = 1f)
        assertChipGlyphHeight(PaperInkIconSizes.Inline)
    }

    @Test
    fun languageChipGlyphKeepsItsPhysicalSizeAtTwoHundredPercentFontScale() {
        composeLanguageChip(fontScale = 2f)
        assertChipGlyphHeight(PaperInkIconSizes.Inline)
    }

    private fun composeLanguageChip(fontScale: Float) {
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density.density, fontScale = fontScale)
            ) {
                AudiobookTheme(darkTheme = true) {
                    Box(Modifier.width(320.dp)) {
                        WorkFeedFilters(
                            selectedGenreIds = emptySet(), sortByTitle = false,
                            genres = genres, onGenresChange = {}, onSortChange = {},
                            contentLanguages = setOf("uk")
                        )
                    }
                }
            }
        }
    }

    private fun assertChipGlyphHeight(expected: Dp) {
        val bounds = compose.onNodeWithTag("feed_language_symbol", useUnmergedTree = true)
            .getUnclippedBoundsInRoot()
        val glyphHeight = bounds.bottom - bounds.top
        assertEquals(
            "the glyph must keep the icon scale's physical size",
            expected.value,
            glyphHeight.value,
            0.5f
        )
        compose.onNodeWithTag("feed_language")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(24.dp)
    }

    @Test
    fun activeFiltersAreVisibleAndCanBeResetFromTheFeed() {
        compose.setContent {
            var genreIds by remember { mutableStateOf(setOf("fantasy")) }
            var durationIds by remember { mutableStateOf(setOf("under_5h")) }
            var sharedOnly by remember { mutableStateOf(true) }
            AudiobookTheme(darkTheme = true) {
                WorkFeedFilters(
                    selectedGenreIds = genreIds,
                    sortByTitle = false,
                    genres = genres,
                    onGenresChange = { genreIds = it },
                    onSortChange = {},
                    selectedDurationBucketIds = durationIds,
                    onDurationBucketsChange = { durationIds = it },
                    sharedLibraryOnly = sharedOnly,
                    onSharedLibraryOnlyChange = { sharedOnly = it }
                )
            }
        }

        compose.onNodeWithTag("feed_active_filters")
            .assertTextEquals("Фентезі · До 5 год · Лише зі спільної бібліотеки")
        compose.onNodeWithTag("feed_filters").assertIsSelected()
        compose.onNodeWithTag("feed_active_filters_reset").performClick()
        compose.onNodeWithTag("feed_active_filters").assertDoesNotExist()
    }

    @Test
    fun originRestrictionAloneMarksTheFilterControlAsSelected() {
        compose.setContent {
            AudiobookTheme(darkTheme = true) {
                WorkFeedFilters(
                    selectedGenreIds = emptySet(), sortByTitle = false,
                    genres = genres, onGenresChange = {}, onSortChange = {},
                    sharedLibraryOnly = true
                )
            }
        }

        compose.onNodeWithTag("feed_filters").assertIsSelected()
        compose.onNodeWithTag("feed_active_filters")
            .assertTextEquals("Лише зі спільної бібліотеки")
    }

    @Test
    fun resetAllInTheSheetAlsoClearsTheOriginRestriction() {
        compose.setContent {
            var sharedOnly by remember { mutableStateOf(true) }
            AudiobookTheme(darkTheme = true) {
                WorkFeedFilterSheet(
                    selectedGenreIds = emptySet(),
                    genres = genres,
                    onGenresChange = {},
                    onDismiss = {},
                    sharedLibraryOnly = sharedOnly,
                    onSharedLibraryOnlyChange = { sharedOnly = it }
                )
            }
        }

        compose.onNodeWithTag("feed_filter_reset").performClick()
        compose.onNodeWithTag("feed_origin_only_shared").assertIsOff()
    }

    private val genres = listOf(
        GenreFacetOption("fantasy", "Фентезі", 1),
        GenreFacetOption("detective", "Детективи", 1)
    )
}
