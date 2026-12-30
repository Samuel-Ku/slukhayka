package com.slukhayka.audiobooks.data.repository

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.slukhayka.audiobooks.data.catalog.SourceCatalog
import com.slukhayka.audiobooks.data.db.AudiobookDao
import com.slukhayka.audiobooks.data.db.AudiobookDatabase
import com.slukhayka.audiobooks.data.db.AudiobookEntity
import com.slukhayka.audiobooks.data.db.EditionEntity
import com.slukhayka.audiobooks.data.db.SourceEntity
import com.slukhayka.audiobooks.data.db.WorkEntity
import com.slukhayka.audiobooks.data.db.WorkSourceEntity
import com.slukhayka.audiobooks.data.imports.LibraryImport
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Repository seam (spec-23 T5, ADR-0007): the «Джерела» section's resolver —
 * every source carrying a Work, from the persisted `work_sources` rows
 * (merge-on-write output), with the source's stream-only marker. Post-merge
 * books list their sources; pre-merge library rows fall back to their own
 * single source.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class WorkSourcesRepositoryTest {

    private lateinit var context: Context
    private lateinit var db: AudiobookDatabase
    private lateinit var dao: AudiobookDao

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AudiobookDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        dao = db.audiobookDao()
    }

    @After
    fun tearDown() {
        db.close()
    }

    // ADR-0002 (#140): the catalog tests construct the Source Catalog module
    // directly — no god module.
    private fun catalog() = SourceCatalog(dao, emptyList(), LibraryImport(dao, context, emptyList()))

    /** Inserts the book row AND its Library Entry (ADR-0009 — the entry
     *  carries the workId the reads join through). */
    private suspend fun libraryBook(
        id: String,
        title: String,
        sourceUrl: String,
        workId: String? = null
    ): AudiobookEntity {
        val book = AudiobookEntity(
            id = id,
            title = title,
            author = "Жан-Крістоф Гранже",
            narrator = "",
            description = "",
            coverDrawableRes = 0,
            coverImageUrl = null,
            genre = "Детектив",
            sourceUrl = sourceUrl,
            isDownloaded = false,
            totalDurationSeconds = 0L,
            totalChapters = 0,
            rating = 0f
        ).also { it.workId = workId }
        dao.insertAudiobooks(listOf(book))
        dao.upsertLibraryEntry(
            id = id,
            workId = workId ?: id,
            isFavorite = false,
            createdAt = 0L,
            downloadProgress = 0f
        )
        return book
    }

    @Test
    fun `book with two sources lists both with their stream-only markers`() = runBlocking {
        val catalog = catalog()
        // One Work carried by soundbooks (downloadable) and lihtar (stream-only).
        val work = WorkEntity(
            id = "w-merge-1",
            mergeKey = "пасажир|жанкрісторгранже",
            title = "Пасажир",
            author = "Жан-Крістоф Гранже",
            addedAt = 0L
        )
        dao.upsertWork(work)
        dao.upsertWorkSource(
            WorkSourceEntity(
                id = "w-merge-1|soundbooks|1",
                workId = work.id,
                sourceId = "soundbooks",
                sourceUrl = "https://sound-books.net/pasazhir.html",
                streamOnly = false,
                addedAt = 0L
            )
        )
        dao.upsertWorkSource(
            WorkSourceEntity(
                id = "w-merge-1|lihtar|1",
                workId = work.id,
                sourceId = "lihtar",
                sourceUrl = "https://lihtar.in.ua/pasazhir.html",
                streamOnly = true,
                addedAt = 0L
            )
        )
        libraryBook("lib-1", "Пасажир", "https://sound-books.net/pasazhir.html", workId = work.id)

        val rows = catalog.sourcesForBook("lib-1")

        assertEquals(2, rows.size)
        val soundbooks = rows.first { it.sourceId == "soundbooks" }
        val lihtar = rows.first { it.sourceId == "lihtar" }
        assertEquals("Sound-Books", soundbooks.sourceName)
        assertEquals("Lihtar", lihtar.sourceName)
        assertFalse(soundbooks.streamOnly)
        assertTrue(lihtar.streamOnly)
        assertEquals("https://sound-books.net/pasazhir.html", soundbooks.url)
    }

    @Test
    fun `source rows carry the exact edition and physical assessment key`() = runBlocking {
        val catalog = catalog()
        val work = WorkEntity(
            id = "w-target-1",
            mergeKey = "пасажир|жанкрісторгранже",
            title = "Пасажир",
            author = "Жан-Крістоф Гранже",
            addedAt = 0L
        )
        dao.upsertWork(work)
        val edition = EditionEntity(
            id = "edition-target",
            workId = work.id,
            narrator = "Читець",
            language = "uk",
            addedAt = 0L
        )
        dao.insertEdition(edition)
        libraryBook("lib-target", "Пасажир", "https://sound-books.net/pasazhir.html", workId = work.id)
        val primaryUrl = "https://sound-books.net/pasazhir.html"
        val alternateUrl = "https://sound-books.net/alternate.html"
        dao.insertSources(
            listOf(
                SourceEntity(
                    id = "soundbooks-edition-target",
                    bookId = "lib-target",
                    editionId = edition.id,
                    type = "soundbooks",
                    url = primaryUrl
                ),
                SourceEntity(
                    id = "alternate-copy",
                    bookId = "lib-target",
                    editionId = edition.id,
                    type = "soundbooks",
                    url = alternateUrl
                )
            )
        )
        dao.upsertWorkSource(
            WorkSourceEntity(
                id = "w-target-1|soundbooks|primary",
                workId = work.id,
                sourceId = "soundbooks",
                sourceUrl = primaryUrl,
                editionId = edition.id,
                addedAt = 0L
            )
        )
        dao.upsertWorkSource(
            WorkSourceEntity(
                id = "w-target-1|soundbooks|alternate",
                workId = work.id,
                sourceId = "soundbooks",
                sourceUrl = alternateUrl,
                editionId = edition.id,
                addedAt = 0L
            )
        )

        val rows = catalog.sourcesForBook("lib-target")

        assertEquals(2, rows.size)
        val primary = rows.first { it.url == primaryUrl }
        val alternate = rows.first { it.url == alternateUrl }
        assertEquals(edition.id, primary.editionId)
        assertEquals("soundbooks", primary.assessmentSourceId)
        assertEquals(edition.id, alternate.editionId)
        assertEquals("alternate-copy", alternate.assessmentSourceId)
    }

    @Test
    fun `pre-merge library row falls back to its own single source`() = runBlocking {
        val catalog = catalog()
        // No workId / no editions yet — the row predates the merge.
        libraryBook("lib-legacy", "Стара книга", "https://sound-books.net/stara.html")

        val rows = catalog.sourcesForBook("lib-legacy")

        assertEquals(1, rows.size)
        assertEquals("soundbooks", rows.single().sourceId)
        assertEquals("Sound-Books", rows.single().sourceName)
        assertFalse(rows.single().streamOnly)
    }

    @Test
    fun `stream-only source policy marks a pre-merge lihtar row`() = runBlocking {
        val catalog = catalog()
        libraryBook("lib-lihtar", "Книга", "https://lihtar.in.ua/kniga.html")

        val rows = catalog.sourcesForBook("lib-lihtar")

        assertEquals(1, rows.size)
        assertTrue(rows.single().streamOnly)
    }

    // --- #1528: a probed page's internal `unknown` marker is not a source ---

    @Test
    fun `a probed work never renders the raw unknown marker as a source row`() = runBlocking {
        val catalog = catalog()
        val work = WorkEntity(
            id = "w-probed-1",
            mergeKey = "неначе сон|",
            title = "Неначе сон",
            author = "",
            addedAt = 0L
        )
        dao.upsertWork(work)
        dao.upsertWorkSource(
            WorkSourceEntity(
                id = "w-probed-1|unknown|1",
                workId = work.id,
                sourceId = "unknown",
                sourceUrl = "https://unknown-site.example/book",
                streamOnly = false,
                addedAt = 0L
            )
        )
        libraryBook("lib-probed", "Неначе сон", "https://unknown-site.example/book", workId = work.id)

        assertEquals(0, catalog.sourcesForBook("lib-probed").size)
    }

    @Test
    fun `a pre-merge unknown-host row renders no source row either`() = runBlocking {
        val catalog = catalog()
        libraryBook("lib-web", "Неначе сон", "https://unknown-site.example/book")

        assertEquals(0, catalog.sourcesForBook("lib-web").size)
    }

    @Test
    fun `unknown book yields no sources`() = runBlocking {
        val catalog = catalog()
        assertEquals(0, catalog.sourcesForBook("missing").size)
    }
}
