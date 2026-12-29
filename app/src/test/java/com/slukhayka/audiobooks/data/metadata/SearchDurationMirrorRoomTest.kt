package com.slukhayka.audiobooks.data.metadata

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.slukhayka.audiobooks.data.EditionId
import com.slukhayka.audiobooks.data.db.AudiobookDao
import com.slukhayka.audiobooks.data.db.AudiobookDatabase
import com.slukhayka.audiobooks.data.db.AudiobookEntity
import com.slukhayka.audiobooks.data.db.EditionEntity
import com.slukhayka.audiobooks.data.db.WorkEntity
import com.slukhayka.audiobooks.data.source.GlobalSearchResult
import com.slukhayka.audiobooks.data.source.GlobalSearchSource
import com.slukhayka.audiobooks.data.source.SourceBook
import com.slukhayka.audiobooks.data.source.mergeGlobalSearchResults
import com.slukhayka.audiobooks.testing.FakeSharedBookMetaStore
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Spec-30 T2 (#217) — the mirror-to-local-database half of the resolver over
 * the REAL SQL (in-memory Room): a shared duration hit lands in the matching
 * library row through the existing duration write path, so the value works
 * offline afterwards; and a locally known duration is never overwritten by
 * the shared cache.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SearchDurationMirrorRoomTest {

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

    private suspend fun seedLibraryRow(
        bookId: String,
        workId: String,
        mergeKey: String,
        totalDurationSeconds: Long = 0L
    ) {
        dao.insertAudiobooks(
            listOf(
                AudiobookEntity(
                    id = bookId,
                    title = "Книга",
                    author = "Автор",
                    narrator = "Читець",
                    description = "",
                    coverDrawableRes = 0,
                    genre = "",
                    sourceUrl = "https://4read.org/kniga.html",
                    totalDurationSeconds = totalDurationSeconds,
                    totalChapters = 7
                )
            )
        )
        dao.insertEdition(
            EditionEntity(
                id = EditionId.forBook(mergeKey, bookId, "Читець"),
                workId = bookId,
                narrator = "Читець"
            )
        )
        dao.upsertLibraryEntry(id = bookId, workId = workId, isFavorite = false, createdAt = 0L, downloadProgress = 0f)
        dao.upsertWork(
            WorkEntity(id = workId, mergeKey = mergeKey, title = "Книга", author = "Автор")
        )
    }

    private fun searchCard(mergeKey: String, url: String = "https://4read.org/kniga.html") =
        GlobalSearchResult(
            title = "Книга",
            author = "Автор",
            narrator = "Читець",
            mergeKey = mergeKey,
            sources = listOf(GlobalSearchSource("4read", "4read", url))
        )

    @Test
    fun `a shared hit mirrors into the real local row via the duration write path`() = runBlocking {
        val mergeKey = "книга|автор"
        seedLibraryRow(bookId = "b1", workId = "w1", mergeKey = mergeKey, totalDurationSeconds = 0L)
        val editionId = EditionId.forBook(mergeKey, "https://4read.org/kniga.html", "Читець")
        val resolver = SearchDurationResolver(dao, FakeSharedBookMetaStore(durationHits = mapOf(editionId to 6_600L)))

        resolver.resolve(listOf(searchCard(mergeKey)))

        // The real SQL row now carries the shared duration (chapters kept).
        val row = dao.getAudiobookById("b1")!!
        assertEquals(6_600L, row.totalDurationSeconds)
        assertEquals(7, row.totalChapters)
    }

    @Test
    fun `a locally known duration is never overwritten by the shared cache`() = runBlocking {
        val mergeKey = "книга|автор"
        seedLibraryRow(bookId = "b1", workId = "w1", mergeKey = mergeKey, totalDurationSeconds = 7_200L)
        val editionId = EditionId.forBook(mergeKey, "https://4read.org/kniga.html", "Читець")
        val resolver = SearchDurationResolver(dao, FakeSharedBookMetaStore(durationHits = mapOf(editionId to 99L)))

        val resolved = resolver.resolve(listOf(searchCard(mergeKey)))

        // The card shows the local value and the shared value never lands.
        assertEquals(7_200L, resolved[0].durationSeconds)
        assertEquals(7_200L, dao.getAudiobookById("b1")!!.totalDurationSeconds)
    }

    @Test
    fun `a local measurement arriving during the shared read survives the mirror`() = runBlocking {
        val key = "книга|автор"
        seedLibraryRow(bookId = "b1", workId = "w1", mergeKey = key)
        val store = object : SharedBookMetaStore by FakeSharedBookMetaStore() {
            override suspend fun getDurations(editionIds: List<String>): Map<String, Long> {
                dao.updateBookStats("b1", 8, 7_200L)
                return mapOf(editionIds.single() to 6_600L)
            }
        }

        val resolved = SearchDurationResolver(dao, store).resolve(listOf(searchCard(key)))

        assertEquals(7_200L, resolved.single().durationSeconds)
        val row = dao.getAudiobookById("b1")!!
        assertEquals(7_200L, row.totalDurationSeconds)
        assertEquals(8, row.totalChapters)
    }

    @Test
    fun `a keyless import mirrors the URL total only to the matching language`() = runBlocking {
        val url = "https://sound-books.net/standalone.html"
        val narrator = "soundbooks narrator"
        val member = SourceBook(title = "Роман", author = "", url = url, sourceId = "soundbooks", language = "uk")
        val card = mergeGlobalSearchResults(listOf(member)).single()
        assertEquals("", card.mergeKey)

        // The imported Edition uses the adapter's local book id. The shared
        // duration uses the stable page URL. Neither has a bibliographic key.
        for (language in listOf("en", "uk")) {
            val id = "soundbooks-standalone-$language"
            dao.insertAudiobooks(
                listOf(
                    AudiobookEntity(
                        id = id, title = member.title, author = "", narrator = narrator,
                        description = "", coverDrawableRes = 0, genre = "", sourceUrl = url,
                        totalDurationSeconds = 0L, totalChapters = 7
                    )
                )
            )
            dao.upsertLibraryEntry(id, id, false, 0L, 0f)
            dao.insertEdition(EditionEntity(EditionId.forBook("", id, narrator, language), id, language, narrator))
        }
        val cacheKey = EditionId.forBook("", url, narrator, "uk")
        val store = FakeSharedBookMetaStore(durationHits = mapOf(cacheKey to 6_600L))
        val resolver = SearchDurationResolver(dao, store)

        assertEquals(6_600L, resolver.resolve(listOf(card)).single().durationSeconds)
        assertEquals(6_600L, dao.getAudiobookById("soundbooks-standalone-uk")!!.totalDurationSeconds)
        assertEquals(0L, dao.getAudiobookById("soundbooks-standalone-en")!!.totalDurationSeconds)
        assertEquals(6_600L, resolver.resolve(listOf(card)).single().durationSeconds)
        assertEquals(listOf(listOf(cacheKey)), store.durationBatches)
    }

    @Test
    fun `a late shared hit cannot fill a row whose narrator changed during the read`() = runBlocking {
        val key = "книга|автор"
        seedLibraryRow(bookId = "b1", workId = "w1", mergeKey = key)
        val oldEdition = EditionId.forBook(key, "b1", "Читець")
        val newNarrator = "Інший читець"
        val newEdition = EditionId.forBook(key, "b1", newNarrator)
        val store = object : SharedBookMetaStore by FakeSharedBookMetaStore() {
            override suspend fun getDurations(editionIds: List<String>): Map<String, Long> {
                assertEquals(listOf(oldEdition), editionIds)
                dao.updateBookMetadata("b1", null, newNarrator, null, null)
                dao.deleteEditionById(oldEdition)
                dao.insertEdition(EditionEntity(newEdition, "b1", narrator = newNarrator))
                return mapOf(oldEdition to 6_600L)
            }
        }

        SearchDurationResolver(dao, store).resolve(listOf(searchCard(key)))

        val row = dao.findBookByEditionId(newEdition)!!
        assertEquals(newNarrator, row.narrator)
        assertEquals(0L, row.totalDurationSeconds)
        assertEquals(7, row.totalChapters)
    }

    @Test
    fun `a shared miss leaves the local row untouched`() = runBlocking {
        val mergeKey = "книга|автор"
        seedLibraryRow(bookId = "b1", workId = "w1", mergeKey = mergeKey, totalDurationSeconds = 0L)
        val resolver = SearchDurationResolver(dao, FakeSharedBookMetaStore(durationHits = emptyMap()))

        val resolved = resolver.resolve(listOf(searchCard(mergeKey)))

        assertNull(resolved[0].durationSeconds)
        assertEquals(0L, dao.getAudiobookById("b1")!!.totalDurationSeconds)
    }
}
