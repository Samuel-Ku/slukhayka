package com.slukhayka.audiobooks.accessibility

import android.app.Application
import android.content.res.Configuration
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.slukhayka.audiobooks.AudiobookApp
import com.slukhayka.audiobooks.IsolatedDatabaseTestRunner
import com.slukhayka.audiobooks.data.EditionId
import com.slukhayka.audiobooks.data.db.AudiobookDatabase
import com.slukhayka.audiobooks.data.db.AudiobookEntity
import com.slukhayka.audiobooks.data.db.ChapterEntity
import com.slukhayka.audiobooks.data.db.PlaybackProgressEntity
import com.slukhayka.audiobooks.data.db.WorkEntity
import com.slukhayka.audiobooks.testing.TestHostActivity
import com.slukhayka.audiobooks.ui.MainViewModel
import com.slukhayka.audiobooks.ui.SelectedTab
import com.slukhayka.audiobooks.ui.theme.AudiobookTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Locale

/**
 * #1890 — the Медіатека header summarises the SAME Work cards the list/grid
 * draw. This is the device counterpart of the Robolectric
 * `LibraryFilteredHeaderTest`: it seeds the isolated scratch database through
 * [IsolatedDatabaseTestRunner], then drives the real LibraryScreen in both
 * layouts under «Усі» and «Слухаю».
 *
 * The fixture has no Source rows or Tracks, and the ViewModel is given an empty
 * collective source list, so the scenario has no network dependency.
 */
@RunWith(AndroidJUnit4::class)
class LibraryFilteredHeaderDeviceTest {

    @get:Rule
    val rule = createAndroidComposeRule<TestHostActivity>()

    private val app: Application
        get() = ApplicationProvider.getApplicationContext()

    private fun book(id: String, title: String, narrator: String, duration: Long) = AudiobookEntity(
        id = id,
        title = title,
        author = "Тарас Шевченко",
        narrator = narrator,
        description = "",
        coverDrawableRes = 0,
        genre = "",
        sourceUrl = "https://fixtures.4read.org/$id.html",
        totalDurationSeconds = duration,
        totalChapters = 1
    )

    private val firstNarration = book("narr-a", "Кобзар", "Іван", 3_600L)
    private val secondNarration = book("narr-b", "Кобзар", "Петро", 7_200L)
    private val newWork = book("new-c", "Інший твір", "Оксана", 10_800L)

    private var scratchDatabase: AudiobookDatabase? = null

    @Before
    fun seedLibrary() {
        require(AudiobookDatabase.databaseNameOverride == IsolatedDatabaseTestRunner.TEST_DATABASE_NAME) {
            "Instrumented runs must use IsolatedDatabaseTestRunner"
        }
        runBlocking(Dispatchers.IO) {
            val database = AudiobookDatabase.getDatabase(app)
            require(database.openHelper.databaseName == IsolatedDatabaseTestRunner.TEST_DATABASE_NAME) {
                "Only the instrumented scratch database may be cleared"
            }
            scratchDatabase = database
            database.clearAllTables()
            val dao = database.audiobookDao()
            dao.insertAudiobooks(listOf(firstNarration, secondNarration, newWork))
            dao.insertChapters(
                listOf(
                    ChapterEntity("${firstNarration.id}-ch0", firstNarration.id, 0, "Розділ 1", 3_600L),
                    ChapterEntity("${secondNarration.id}-ch0", secondNarration.id, 0, "Розділ 1", 7_200L),
                    ChapterEntity("${newWork.id}-ch0", newWork.id, 0, "Розділ 1", 10_800L)
                )
            )
            dao.upsertWork(
                WorkEntity(
                    id = "work-kobzar",
                    mergeKey = "work-kobzar",
                    title = firstNarration.title,
                    author = firstNarration.author,
                    addedAt = 1L
                )
            )
            dao.upsertLibraryEntry(firstNarration.id, "work-kobzar", false, 1L, 0f)
            dao.upsertLibraryEntry(secondNarration.id, "work-kobzar", false, 1L, 0f)
            dao.upsertLibraryEntry(newWork.id, newWork.id, false, 2L, 0f)
            dao.savePlaybackProgress(
                PlaybackProgressEntity(
                    editionId = EditionId.forBook("work-kobzar", firstNarration.id, firstNarration.narrator),
                    bookId = firstNarration.id,
                    currentPositionSeconds = 3_000L,
                    lastListenedAt = 2L
                )
            )
            dao.savePlaybackProgress(
                PlaybackProgressEntity(
                    editionId = EditionId.forBook("work-kobzar", secondNarration.id, secondNarration.narrator),
                    bookId = secondNarration.id,
                    currentPositionSeconds = 3_600L,
                    lastListenedAt = 1L
                )
            )
        }
    }

    @After
    fun clearLibrary() {
        val database = scratchDatabase ?: return
        runBlocking(Dispatchers.IO) {
            database.clearAllTables()
        }
    }

    @Test
    fun filteredHeaderTotalsFollowShownWorkCardsInListAndGrid() {
        val viewModel = MainViewModel(app, collectiveSources = { emptyList() })
        val activity = rule.activity
        rule.setContent {
            val base = LocalContext.current
            val configuration = Configuration(LocalConfiguration.current).apply {
                setLocale(Locale.forLanguageTag("uk"))
            }
            val localized = base.createConfigurationContext(configuration)
            CompositionLocalProvider(
                LocalContext provides localized,
                LocalConfiguration provides configuration,
                LocalActivityResultRegistryOwner provides activity,
                LocalOnBackPressedDispatcherOwner provides activity
            ) {
                AudiobookTheme(darkTheme = true) {
                    AudiobookApp(viewModel = viewModel)
                }
            }
        }
        rule.waitForIdle()
        rule.runOnUiThread { viewModel.selectTab(SelectedTab.LIBRARY) }
        awaitTag("library_screen")
        awaitTag("library_book_item_${firstNarration.id}")

        // ALL: two Works (both narrations share one card), primary narration A.
        assertHeader("2 книги · 4 год")
        assertCards(shown = setOf(firstNarration.id, newWork.id), hidden = setOf(secondNarration.id))
        toggleLayoutAndAssert(
            expectedHeader = "2 книги · 4 год",
            shown = setOf(firstNarration.id, newWork.id),
            hidden = setOf(secondNarration.id)
        )

        // LISTENING: only the Work with two narrations remains, still one card.
        rule.onNodeWithTag("library_status_listening").performClick()
        awaitTag("library_results_summary")
        awaitGone("library_book_item_${newWork.id}")
        assertHeader("1 книга · 1 год")
        assertCards(shown = setOf(firstNarration.id), hidden = setOf(secondNarration.id, newWork.id))
        rule.onNodeWithTag("library_results_summary")
            .assertTextEquals("Слухаю · 1 книжка")
        toggleLayoutAndAssert(
            expectedHeader = "1 книга · 1 год",
            shown = setOf(firstNarration.id),
            hidden = setOf(secondNarration.id, newWork.id)
        )
        rule.onNodeWithTag("library_results_summary")
            .assertTextEquals("Слухаю · 1 книжка")
    }

    private fun toggleLayoutAndAssert(
        expectedHeader: String,
        shown: Set<String>,
        hidden: Set<String>
    ) {
        val primary = firstNarration.id
        val listTag = "library_row_progress_$primary"
        val tileTag = "library_tile_progress_$primary"
        val showingList = hasTag(listTag)
        assertTrue(
            "the primary narration is drawn in one of the two layouts",
            showingList || hasTag(tileTag)
        )
        rule.onNodeWithTag("library_toggle_layout").performClick()
        if (showingList) {
            awaitTag(tileTag)
            awaitGone(listTag)
        } else {
            awaitTag(listTag)
            awaitGone(tileTag)
        }
        assertHeader(expectedHeader)
        assertCards(shown, hidden)
    }

    private fun assertHeader(text: String) {
        rule.onNodeWithTag("tab_header_subtitle", useUnmergedTree = true)
            .assertTextEquals(text)
    }

    private fun assertCards(shown: Set<String>, hidden: Set<String>) {
        shown.forEach { awaitTag("library_book_item_$it") }
        hidden.forEach { awaitGone("library_book_item_$it") }
    }

    private fun hasTag(tag: String): Boolean = runCatching {
        rule.onAllNodesWithTag(tag, useUnmergedTree = true)
            .fetchSemanticsNodes()
            .isNotEmpty()
    }.getOrDefault(false)

    private fun awaitTag(tag: String) {
        rule.waitUntil(20_000) { hasTag(tag) }
    }

    private fun awaitGone(tag: String) {
        rule.waitUntil(20_000) { !hasTag(tag) }
    }
}
