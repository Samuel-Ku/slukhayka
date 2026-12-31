package com.slukhayka.audiobooks.ui.snapshots

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.core.app.ApplicationProvider
import com.github.takahirom.roborazzi.captureRoboImage
import com.slukhayka.audiobooks.App
import com.slukhayka.audiobooks.data.db.AudiobookDatabase
import com.slukhayka.audiobooks.data.collective.PrefsColdStartSeedFlag
import com.slukhayka.audiobooks.testing.TestDataFactory
import com.slukhayka.audiobooks.ui.MainViewModel
import com.slukhayka.audiobooks.ui.library.*
import com.slukhayka.audiobooks.ui.screens.*
import com.slukhayka.audiobooks.ui.theme.PaperInkTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "uk-rUA-w411dp-h891dp-420dpi")
class ListeningRoutesSnapshotTest {
    @get:Rule val compose = createComposeRule()

    private val app = ApplicationProvider.getApplicationContext<App>()
    private val books = TestDataFactory.dataBooks().map { it.copy(sourceUrl = "file:///${it.id}.wav") }
    private val chapters = TestDataFactory.dataChapters(books)

    private fun library(): MainViewModel {
        PrefsColdStartSeedFlag(app).markDone()
        runBlocking(Dispatchers.IO) {
            // Robolectric reuses the process-scoped Room instance across snapshot classes.
            AudiobookDatabase.getDatabase(app).clearAllTables()
            app.audiobookDao.insertAudiobooks(books)
            app.audiobookDao.insertChapters(chapters)
            books.forEach { app.audiobookDao.upsertLibraryEntry(it.id, it.id, false, 1L, 0f) }
        }
        return MainViewModel(app, collectiveSources = { emptyList() })
    }

    private fun capture(name: String, ready: SemanticsMatcher) {
        compose.waitUntil(15000) { compose.onAllNodes(ready, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(isRoot() and hasAnyDescendant(ready), useUnmergedTree = true)
            .captureRoboImage("src/test/snapshots/$name.png")
    }

    @Test fun listeningWithOtherBooks() {
        val progress = TestDataFactory.seedPlaybackProgress(books.take(1), 1, 120)
        val rows = buildLibraryBooks(books, progress, chapters.groupBy { it.bookId })
        compose.setContent {
            val scope = rememberCoroutineScope()
            val shelves = remember(scope) {
                ListenShelvesModule(scope = scope, composedBooks = flowOf(rows), nextInSeries = flowOf(null),
                    finishedWorkIds = flowOf(emptySet()), prefs = ListenPrefsStore(app),
                    copyForApp = { ResourceListenCopy.forApp(app) }, now = { TestDataFactory.FIXED_CLOCK_MS + 60000 })
            }
            PaperInkTheme(darkTheme = true) {
                ListenScreen(shelves, {}, {}, {}, {}, {}, shelves::dismissBook)
            }
        }
        capture("route_listen", hasTestTag("listen_hero_panel"))
    }

    private fun openLocalBook() {
        val vm = library()
        vm.selectBook(books.first().id)
        compose.setContent {
            PaperInkTheme(darkTheme = true) {
                BookDetailScreen(vm, vm.listeningState, vm.offlineDownloads, vm.libraryEntries, vm.personBookmarks)
            }
        }
        compose.waitUntil(15_000) { compose.onAllNodesWithTag("play_book_button").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("play_book_button").assertIsDisplayed()
    }

    @Test fun localBookWithPlaybackActions() {
        openLocalBook()
        capture("route_book", hasTestTag("play_book_button"))
    }

    @Test
    @Config(qualifiers = "uk-rUA-w411dp-h600dp-420dpi")
    fun bookDetailScrollsBehindTopBar() {
        openLocalBook()
        val artwork = compose.onNodeWithTag("book_detail_cover", useUnmergedTree = true)
        val menu = compose.onNodeWithTag("book_detail_delete_trigger")
        val toolbarBottom = menu.fetchSemanticsNode().boundsInRoot.bottom
        check(artwork.fetchSemanticsNode().boundsInRoot.top >= toolbarBottom)

        val scrollDistance = with(compose.density) { 32.dp.toPx() }
        compose.onNodeWithTag("book_detail_screen").performSemanticsAction(SemanticsActions.ScrollBy) {
            it(0f, scrollDistance)
        }
        compose.waitUntil(5_000) { artwork.fetchSemanticsNode().boundsInRoot.top < toolbarBottom }
        menu.assertIsDisplayed()
    }

    @Test fun searchLocalLibrary() {
        val vm = library()
        compose.setContent {
            PaperInkTheme(darkTheme = true) {
                Surface(Modifier.fillMaxSize()) {
                    HomeScreen(vm, vm.libraryEntries, vm.sourceCatalog, vm.personBookmarks,
                        vm.durationEnrichment, vm.chapterDurationProbe, vm.updateChecker,
                        onBookClick = {}, onPlayClick = {})
                }
            }
        }
        // Let HomeScreen subscribe to Room before changing the query, as on a real tap.
        // One letter keeps the search local.
        compose.runOnIdle { vm.updateSearchQuery("Н") }
        // The query, the library and the result rows arrive independently.
        // Capture the complete local result, not a title during the first layout.
        val expected = listOf("У вашій медіатеці (2)", "451° за Фаренгейтом", "Нейромант")
        compose.waitUntil(15_000) {
            expected.all { compose.onNodeWithText(it, useUnmergedTree = true).isDisplayed() }
        }
        compose.onNodeWithText("1984", useUnmergedTree = true).assertDoesNotExist()
        capture("route_search", hasTestTag("search_library_header"))
    }
}
