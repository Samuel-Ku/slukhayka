package com.slukhayka.audiobooks.data.catalog

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.slukhayka.audiobooks.data.db.AudiobookDao
import com.slukhayka.audiobooks.data.db.AudiobookDatabase
import com.slukhayka.audiobooks.data.db.AudiobookEntity
import com.slukhayka.audiobooks.data.db.ChapterEntity
import com.slukhayka.audiobooks.data.db.EditionEntity
import com.slukhayka.audiobooks.data.db.SourceEntity
import com.slukhayka.audiobooks.data.db.SourceTrackEntity
import com.slukhayka.audiobooks.data.db.WorkEntity
import com.slukhayka.audiobooks.data.db.WorkSourceEntity
import com.slukhayka.audiobooks.data.imports.LibraryImport
import com.slukhayka.audiobooks.data.metadata.SourceContentAssessmentStore
import com.slukhayka.audiobooks.data.metadata.SourceContentFinding
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SourceContentAssessmentPlaybackTest {
    private lateinit var context: Context
    private lateinit var db: AudiobookDatabase
    private lateinit var dao: AudiobookDao
    private lateinit var store: SourceContentAssessmentStore

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.getSharedPreferences("source_content_assessments", Context.MODE_PRIVATE).edit().clear().commit()
        db = Room.inMemoryDatabaseBuilder(context, AudiobookDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        dao = db.audiobookDao()
        store = SourceContentAssessmentStore(context)
    }

    @After
    fun tearDown() {
        db.close()
    }

    private suspend fun seedTwoSources(bookId: String, editionId: String) {
        val primaryUrl = "https://sound-books.net/$bookId.html"
        val alternateUrl = "https://sound-books.net/$bookId-alt.html"
        val work = WorkEntity(
            id = "$bookId-work",
            mergeKey = "книга|автор",
            title = "Книга",
            author = "Автор",
            addedAt = 0L
        )
        dao.upsertWork(work)
        dao.insertAudiobooks(
            listOf(
                AudiobookEntity(
                    id = bookId,
                    title = "Книга",
                    author = "Автор",
                    narrator = "",
                    description = "",
                    coverDrawableRes = 0,
                    sourceUrl = primaryUrl,
                    genre = ""
                ).also { it.workId = work.id }
            )
        )
        dao.insertEdition(
            EditionEntity(id = editionId, workId = work.id, narrator = "", totalChapters = 1)
        )
        dao.insertChapters(
            listOf(
                ChapterEntity(
                    id = "$bookId-ch0",
                    bookId = bookId,
                    chapterIndex = 0,
                    title = "Розділ 1",
                    durationSeconds = 60L,
                    editionId = editionId
                )
            )
        )
        dao.insertSources(
            listOf(
                SourceEntity(
                    id = "soundbooks-$editionId",
                    bookId = bookId,
                    editionId = editionId,
                    type = "soundbooks",
                    url = primaryUrl
                ),
                SourceEntity(
                    id = "alternate-copy-$bookId",
                    bookId = bookId,
                    editionId = editionId,
                    type = "soundbooks",
                    url = alternateUrl
                )
            )
        )
        dao.insertTracks(
            listOf(
                SourceTrackEntity(
                    id = "$bookId-primary-tr0",
                    sourceId = "soundbooks-$editionId",
                    trackIndex = 0,
                    url = "https://audio.test/$bookId-primary.mp3"
                ),
                SourceTrackEntity(
                    id = "$bookId-alt-tr0",
                    sourceId = "alternate-copy-$bookId",
                    trackIndex = 0,
                    url = "https://audio.test/$bookId-alt.mp3"
                )
            )
        )
        dao.upsertWorkSource(
            WorkSourceEntity(
                id = "$bookId|soundbooks|primary",
                workId = work.id,
                sourceId = "soundbooks",
                sourceUrl = primaryUrl,
                editionId = editionId,
                addedAt = 0L
            )
        )
        dao.upsertWorkSource(
            WorkSourceEntity(
                id = "$bookId|soundbooks|alternate",
                workId = work.id,
                sourceId = "soundbooks",
                sourceUrl = alternateUrl,
                editionId = editionId,
                addedAt = 0L
            )
        )
    }

    @Test
    fun `suspicion keeps both copies while confirmed substitution removes only that source and keeps the healthy copy`() =
        runBlocking {
            val bookId = "book-1"
            val editionId = "edition-1"
            seedTwoSources(bookId, editionId)
            val catalog = SourceCatalog(
                dao,
                emptyList(),
                LibraryImport(dao, context, emptyList()),
                contentAssessments = store
            )

            assertEquals(2, catalog.storedEditionSources(bookId).size)

            store.report(
                "soundbooks",
                editionId,
                SourceContentFinding.WRONG_WORK,
                10L,
                "Listener heard a different book"
            )
            assertEquals(2, catalog.storedEditionSources(bookId).size)
            assertNotNull(catalog.getPlayableChapters(bookId).single().track)

            val recheck = store.beginRecheck("soundbooks", editionId)
            assertTrue(
                store.completeAfterListening(
                    recheck,
                    SourceContentFinding.WRONG_WORK,
                    "Heard a different book from the start",
                    20L
                )
            )
            val remaining = catalog.storedEditionSources(bookId)
            assertEquals(1, remaining.size)
            assertEquals("alternate-copy-$bookId", remaining.single().single().track?.sourceId)
            assertEquals("$bookId-alt-tr0", remaining.single().single().track?.id)
            assertEquals("alternate-copy-$bookId", catalog.getPlayableChapters(bookId).single().track?.sourceId)
            assertNotNull(catalog.getPlayableChapters(bookId).single().track)

            assertTrue(
                store.completeAfterListening(
                    store.beginRecheck("alternate-copy-$bookId", editionId),
                    SourceContentFinding.WRONG_WORK,
                    "Heard a different book here too",
                    30L
                )
            )
            assertTrue(catalog.storedEditionSources(bookId).isEmpty())
            assertNull(catalog.getPlayableChapters(bookId).single().track)
        }

    @Test
    fun `blocked source row remains addressable for exact recheck and clears after heard confirmation`() =
        runBlocking {
            val bookId = "book-3"
            val editionId = "edition-3"
            seedTwoSources(bookId, editionId)
            val catalog = SourceCatalog(
                dao,
                emptyList(),
                LibraryImport(dao, context, emptyList()),
                contentAssessments = store
            )
            assertTrue(
                store.completeAfterListening(
                    store.beginRecheck("soundbooks", editionId),
                    SourceContentFinding.WRONG_WORK,
                    "Heard a different book",
                    20L
                )
            )
            assertEquals(1, catalog.storedEditionSources(bookId).size)

            val blockedRow = catalog.sourcesForBook(bookId)
                .single { it.assessmentSourceId == "soundbooks" }
            assertEquals(editionId, blockedRow.editionId)
            assertEquals(SourceContentFinding.WRONG_WORK, store.get("soundbooks", editionId)!!.finding)

            assertTrue(
                store.completeAfterListening(
                    store.beginRecheck(blockedRow.assessmentSourceId!!, blockedRow.editionId!!),
                    SourceContentFinding.FULL_TEXT,
                    "Heard the full recording on the same row",
                    30L
                )
            )
            assertEquals(2, catalog.storedEditionSources(bookId).size)
            assertNotNull(catalog.getPlayableChapters(bookId).single().track)
            assertTrue(store.get("soundbooks", editionId)!!.verifiedClean)
        }

    @Test
    fun `automatic structure suspicion never confirms a replacement`() = runBlocking {
        val bookId = "book-2"
        val editionId = "edition-2"
        seedTwoSources(bookId, editionId)
        val catalog = SourceCatalog(
            dao,
            emptyList(),
            LibraryImport(dao, context, emptyList()),
            contentAssessments = store
        )
        store.report(
            "soundbooks",
            editionId,
            SourceContentFinding.MISSING_CHAPTER,
            10L,
            "Listener heard a chapter gap"
        )
        assertEquals(2, catalog.storedEditionSources(bookId).size)
        assertEquals(
            com.slukhayka.audiobooks.data.metadata.SourceContentConfidence.SUSPECTED,
            store.get("soundbooks", editionId)!!.confidence
        )
        assertNotNull(catalog.getPlayableChapters(bookId).single().track)
    }
}
