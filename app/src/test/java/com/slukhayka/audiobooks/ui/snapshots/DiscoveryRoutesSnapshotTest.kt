package com.slukhayka.audiobooks.ui.snapshots

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onRoot
import androidx.test.core.app.ApplicationProvider
import com.github.takahirom.roborazzi.RobolectricDeviceQualifiers
import com.github.takahirom.roborazzi.captureRoboImage
import com.slukhayka.audiobooks.App
import com.slukhayka.audiobooks.data.db.AudiobookDatabase
import com.slukhayka.audiobooks.R
import com.slukhayka.audiobooks.data.authors.AuthorSummary
import com.slukhayka.audiobooks.data.catalog.CatalogPerson
import com.slukhayka.audiobooks.data.collective.PrefsColdStartSeedFlag
import com.slukhayka.audiobooks.data.collections.CollectionMatcher
import com.slukhayka.audiobooks.data.db.PersonRole
import com.slukhayka.audiobooks.data.db.PopularityAssertionEntity
import com.slukhayka.audiobooks.data.source.GlobalSearchResult
import com.slukhayka.audiobooks.testing.TestDataFactory
import com.slukhayka.audiobooks.ui.MainViewModel
import com.slukhayka.audiobooks.ui.PeopleKind
import com.slukhayka.audiobooks.ui.PeopleKindType
import com.slukhayka.audiobooks.ui.screens.AuthorsIndexScreen
import com.slukhayka.audiobooks.ui.screens.BookListScreen
import com.slukhayka.audiobooks.ui.screens.CollectionsIndexContent
import com.slukhayka.audiobooks.ui.screens.DiscoveryCollectionBook
import com.slukhayka.audiobooks.ui.screens.DiscoveryCollectionScreen
import com.slukhayka.audiobooks.ui.screens.LibraryRatingScreen
import com.slukhayka.audiobooks.ui.screens.PeopleScreen
import com.slukhayka.audiobooks.ui.screens.PersonBooksScreen
import com.slukhayka.audiobooks.ui.screens.SeriesScreen
import com.slukhayka.audiobooks.ui.theme.PaperInkTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "uk-rUA-" + RobolectricDeviceQualifiers.Pixel8)
class DiscoveryRoutesSnapshotTest {
    @get:Rule val compose = createComposeRule()

    private val author = "Михайло Коцюбинський"
    private val cycle = "Епоха божевілля"
    private val voices = listOf("Олена Левченко", "Дмитро Лісовий", "Марія Яворська")

    private fun capture(file: String, visible: String, content: @Composable () -> Unit) {
        compose.setContent { PaperInkTheme(darkTheme = true) { content() } }
        val rows = compose.onAllNodesWithText(visible, useUnmergedTree = true)
        compose.waitUntil(15_000) { rows.fetchSemanticsNodes().isNotEmpty() }
        rows.onFirst().assertIsDisplayed()
        compose.onRoot().captureRoboImage("src/test/snapshots/$file.png")
    }

    /** Exercise the production Room joins for ownership, authorship, narration and rating. */
    private fun library(series: Boolean = false): MainViewModel {
        val app = ApplicationProvider.getApplicationContext<App>()
        PrefsColdStartSeedFlag(app).markDone()
        val model = MainViewModel(app)
        val titles = if (series) listOf("Трохи ненависті", "Проблема з миром", "Мудрість натовпів")
            else listOf("Intermezzo", "Дорогою ціною", "Тіні забутих предків")
        val dao = app.audiobookDao
        runBlocking(Dispatchers.IO) {
            // Robolectric reuses the process-scoped Room instance across snapshot classes.
            AudiobookDatabase.getDatabase(app).clearAllTables()
            TestDataFactory.dataBooks().forEachIndexed { index, fixture ->
                val url = "file:///discovery-$index.wav"
                val work = model.sourceCatalog.writeWorkEdition(
                    sourceId = "local", title = titles[index], author = if (series) "Джо Аберкромбі" else author,
                    narrator = voices[index], sourceUrl = url, language = "uk",
                    durationSeconds = fixture.totalDurationSeconds,
                    seriesTitle = cycle.takeIf { series }, seriesIndex = (index + 1).takeIf { series }
                ).work
                dao.insertAudiobooks(listOf(fixture.copy(
                    id = work.id, title = work.title, author = work.author,
                    narrator = voices[index], sourceUrl = url, isDownloaded = false
                )))
                dao.upsertLibraryEntry(work.id, work.id, false, TestDataFactory.FIXED_CLOCK_MS, 0f)
                dao.upsertPopularityAssertions(listOf(PopularityAssertionEntity(
                    id = "score-$index", kind = PopularityAssertionEntity.KIND_RATING,
                    mergeKey = work.mergeKey, rawValue = listOf("4.9", "4.7", "4.4")[index],
                    sourceId = "local", observedAt = TestDataFactory.FIXED_CLOCK_MS
                )))
            }
        }
        return model
    }

    @Test fun genreBooks() {
        // GenreScreen delegates the entire loaded state to BookListScreen. Keep the
        // provider fetch out of the snapshot and supply its resolved list directly.
        val books = TestDataFactory.dataBooks().map { it.copy(genre = "Фантастика") }
        capture("discovery_genre_books", books.first().title) {
            BookListScreen(
                title = "Фантастика",
                countLabel = pluralStringResource(R.plurals.genre_book_count, books.size, books.size),
                emptyMessage = stringResource(R.string.secondary_genre_empty),
                isLoading = false, books = books, onBackClick = {}, onBookClick = {},
                onPlayClick = {}, testTag = "genre_screen"
            )
        }
    }

    @Test fun seriesBooks() {
        val model = library(series = true)
        model.openSeries(cycle, "")
        capture("discovery_series_books", "Трохи ненависті") { SeriesScreen(model, {}, {}) }
    }

    private val collectionBooks = TestDataFactory.dataBooks().map { book ->
        GlobalSearchResult(title = book.title, author = book.author, mergeKey = book.id, sources = emptyList())
    }

    @Test fun collections() {
        val lists = listOf(
            CollectionMatcher.MatchedCollection(
                id = "worlds", name = "Між світами", sourceNote = "assets", books = collectionBooks
            ),
            CollectionMatcher.MatchedCollection(
                id = "future", name = "Антиутопії", sourceNote = "assets", books = collectionBooks.drop(1)
            )
        )
        capture("discovery_collections", lists.first().name) {
            CollectionsIndexContent(lists, onBookClick = {}, onRefreshCatalog = {}, onIndexBackClick = {})
        }
    }

    @Test fun collectionBooks() {
        val books = collectionBooks.map { DiscoveryCollectionBook(it) }
        capture("discovery_collection_books", books.first().result.title) {
            DiscoveryCollectionScreen("Між світами", books, {}, {}, {})
        }
    }

    @Test fun libraryRanking() {
        val model = library()
        model.openTop100()
        capture("discovery_library_ranking", "Intermezzo") { LibraryRatingScreen(model, {}, {}) }
    }

    @Test fun authorIndex() {
        val authors = listOf("Іван Багряний", "Леся Українка", author, "Ольга Кобилянська", "Тарас Шевченко")
            .mapIndexed { i, name -> AuthorSummary("author-$i", name, name.lowercase(), i + 1) }
        capture("discovery_authors", author) { AuthorsIndexScreen(authors, {}, {}) }
    }

    @Test fun narratorIndex() {
        val model = library()
        model.openPeople(PeopleKind(PeopleKindType.NARRATORS, ""))
        capture("discovery_narrators", voices.first()) { PeopleScreen(model, {}, {}, {}) }
    }

    @Test fun authorBooks() {
        val model = library()
        model.openPersonBooks(CatalogPerson(name = author, path = "", bookCount = 3, role = PersonRole.AUTHOR))
        capture("discovery_author_books", "Intermezzo") {
            PersonBooksScreen(model, model.personBookmarks, {}, {})
        }
    }
}
