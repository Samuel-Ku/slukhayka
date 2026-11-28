package com.slukhayka.audiobooks.ui.snapshots

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.github.takahirom.roborazzi.RobolectricDeviceQualifiers
import com.github.takahirom.roborazzi.captureRoboImage
import com.slukhayka.audiobooks.ui.screens.WorkFeedFilters
import com.slukhayka.audiobooks.data.db.GenreFacetOption
import com.slukhayka.audiobooks.data.metadata.FacetDurationBucket
import com.slukhayka.audiobooks.ui.theme.AudiobookTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Public Compose seam for the compact spec-42 T1 feed toolbar and sheet. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "uk-rUA-" + RobolectricDeviceQualifiers.Pixel8, sdk = [36])
class WorkFeedToolbarSnapshotTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun resting_toolbar_has_one_sort_control_and_one_filter_control() {
        var selectedSort: Boolean? = null
        setToolbar(sortByTitle = false, selectedGenres = { emptySet() }, onSortChange = { selectedSort = it })

        composeTestRule.onAllNodesWithTag("feed_sort").assertCountEquals(1)
        composeTestRule.onNodeWithText("За назвою").assertDoesNotExist()
        composeTestRule.onNodeWithTag("feed_filters").assertIsDisplayed().assertContentDescriptionEquals("Фільтри")
        composeTestRule.onNodeWithText("Усі джерела").assertDoesNotExist()

        composeTestRule.onNodeWithTag("feed_sort").assertContentDescriptionEquals("Нещодавно додані").performClick()
        composeTestRule.onNodeWithText("За назвою").assertExists().performClick()
        assertEquals(true, selectedSort)
    }

    @Test
    fun filter_sheet_applies_multi_genre_toggle_immediately_and_reset_clears_all() {
        var genres by mutableStateOf<Set<String>>(emptySet())
        setToolbar(
            sortByTitle = false,
            selectedGenres = { genres },
            onGenresChange = { genres = it }
        )

        composeTestRule.onNodeWithTag("feed_filters").performClick()
        composeTestRule.onNodeWithText("Жанри").assertExists()
        composeTestRule.onNodeWithTag("feed_genre_fantasy").assertTextEquals("Фентезі · 1").assertIsNotSelected().performClick().assertIsSelected()
        composeTestRule.onNodeWithTag("feed_genre_detective").assertTextEquals("Детективи · 1").assertIsNotSelected().performClick().assertIsSelected()
        assertEquals(setOf("fantasy", "detective"), genres)

        composeTestRule.onNodeWithTag("feed_genre_fantasy").assertTextEquals("Фентезі · 1").performClick().assertIsNotSelected()
        assertEquals(setOf("detective"), genres)

        composeTestRule.onRoot().captureRoboImage(
            filePath = "src/test/snapshots/work_feed_filter_sheet.png"
        )

        composeTestRule.onNodeWithTag("feed_filter_done").assertTextEquals("Готово").performClick()
        composeTestRule.onNodeWithTag("feed_active_filters_reset").assertIsDisplayed()
        assertEquals(setOf("detective"), genres)

        composeTestRule.onNodeWithTag("feed_filters").performClick()
        composeTestRule.onNodeWithTag("feed_filter_reset").assertTextEquals("Скинути все").performClick()
        assertEquals(emptySet<String>(), genres)
    }

    @Test
    fun long_genre_list_scrolls_while_actions_stay_reachable() {
        var selectedGenres by mutableStateOf<Set<String>>(emptySet())
        setToolbar(
            sortByTitle = false,
            selectedGenres = { selectedGenres },
            genres = (1..30).map { GenreFacetOption("genre-$it", "Жанр $it", 1) },
            onGenresChange = { selectedGenres = it }
        )

        composeTestRule.onNodeWithTag("feed_filters").performClick()
        composeTestRule.onNodeWithTag("feed_filter_reset").assertTextEquals("Скинути все").assertIsDisplayed()
        composeTestRule.onNodeWithTag("feed_filter_done").assertTextEquals("Готово").assertIsDisplayed()
        composeTestRule.onNodeWithTag("feed_genre_genre-30").assertTextEquals("Жанр 30 · 1").performScrollTo().performClick()
        assertEquals(setOf("genre-30"), selectedGenres)
        composeTestRule.onNodeWithTag("feed_filter_reset").assertTextEquals("Скинути все").assertIsDisplayed()
        composeTestRule.onNodeWithTag("feed_filter_done").assertTextEquals("Готово").assertIsDisplayed()
    }

    @Test
    fun duration_toggles_apply_immediately_without_resetting_genres_and_reset_clears_both() {
        var selectedGenres by mutableStateOf(setOf("fantasy"))
        var selectedDurations by mutableStateOf<Set<String>>(emptySet())
        setToolbar(
            sortByTitle = false,
            selectedGenres = { selectedGenres },
            selectedDurations = { selectedDurations },
            onGenresChange = { selectedGenres = it },
            onDurationsChange = { selectedDurations = it }
        )

        composeTestRule.onNodeWithTag("feed_filters").performClick()
        composeTestRule.onNodeWithText("Тривалість").assertExists()
        composeTestRule.onNodeWithTag("feed_duration_${FacetDurationBucket.UNDER_FIVE_HOURS.wireName}").assertTextEquals("До 5 год").assertIsNotSelected().performClick().assertIsSelected()
        composeTestRule.onNodeWithTag("feed_duration_${FacetDurationBucket.TEN_TO_TWENTY_HOURS.wireName}").assertTextEquals("10–20 год").assertIsNotSelected().performClick().assertIsSelected()
        assertEquals(
            setOf(
                FacetDurationBucket.UNDER_FIVE_HOURS.wireName,
                FacetDurationBucket.TEN_TO_TWENTY_HOURS.wireName
            ),
            selectedDurations
        )
        assertEquals(setOf("fantasy"), selectedGenres)
        composeTestRule.onNodeWithTag("feed_genre_fantasy").assertTextEquals("Фентезі · 1").assertIsSelected()

        composeTestRule.onNodeWithTag("feed_filter_reset").assertTextEquals("Скинути все").performClick()
        assertEquals(emptySet<String>(), selectedGenres)
        assertEquals(emptySet<String>(), selectedDurations)
    }

    private fun setToolbar(
        sortByTitle: Boolean,
        selectedGenres: () -> Set<String>,
        selectedDurations: () -> Set<String> = { emptySet() },
        genres: List<GenreFacetOption> = listOf(
            GenreFacetOption("fantasy", "Фентезі", 1),
            GenreFacetOption("detective", "Детективи", 1)
        ),
        onGenresChange: (Set<String>) -> Unit = {},
        onDurationsChange: (Set<String>) -> Unit = {},
        onSortChange: (Boolean) -> Unit = {},
        sharedLibraryOnly: () -> Boolean = { false },
        onSharedLibraryOnlyChange: (Boolean) -> Unit = {}
    ) {
        composeTestRule.setContent {
            AudiobookTheme(darkTheme = true) {
                Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    WorkFeedFilters(
                        selectedGenreIds = selectedGenres(),
                        selectedDurationBucketIds = selectedDurations(),
                        sortByTitle = sortByTitle,
                        genres = genres,
                        onGenresChange = onGenresChange,
                        onDurationBucketsChange = onDurationsChange,
                        onSortChange = onSortChange,
                        sharedLibraryOnly = sharedLibraryOnly(),
                        onSharedLibraryOnlyChange = onSharedLibraryOnlyChange
                    )
                }
            }
        }
    }

    /**
     * #831 AC3 — the origin filter is a control IN this sheet, not a second
     * rail (ADR-0015), so the assertion is that it is reachable from the same
     * trigger every other filter uses and that it reports its own state.
     */
    @Test
    fun origin_filter_toggles_from_the_same_sheet() {
        var onlyShared by mutableStateOf(false)
        setToolbar(
            sortByTitle = false,
            selectedGenres = { emptySet() },
            sharedLibraryOnly = { onlyShared },
            onSharedLibraryOnlyChange = { onlyShared = it }
        )

        composeTestRule.onNodeWithTag("feed_filters").performClick()
        composeTestRule.onNodeWithText("Походження").assertExists()
        composeTestRule.onNodeWithTag("feed_origin_only_shared")
            .assertIsOff()
            .performClick()
            .assertIsOn()
        assertTrue("перемикач мусить повідомити власника", onlyShared)

        composeTestRule.onNodeWithTag("feed_origin_only_shared").performClick().assertIsOff()
        assertFalse(onlyShared)
    }
}
