package com.slukhayka.audiobooks.data.catalog

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.slukhayka.audiobooks.data.db.AudiobookDatabase
import com.slukhayka.audiobooks.data.db.AudiobookEntity
import com.slukhayka.audiobooks.data.db.EditionEntity
import com.slukhayka.audiobooks.data.db.PlaybackProgressEntity
import com.slukhayka.audiobooks.data.db.WorkEntity
import com.slukhayka.audiobooks.data.imports.LibraryImport
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ResumeLibraryBookTest {
    @Test
    fun candidatesMatchLibraryFilterAndKeepResumePriority() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, AudiobookDatabase::class.java).build()
        try {
            val dao = db.audiobookDao()
            val catalog = SourceCatalog(dao, emptyList(), LibraryImport(dao, context, emptyList()))
            suspend fun add(id: String, work: String, key: String) {
                dao.upsertWork(WorkEntity(work, key, work, "Автор"))
                dao.insertAudiobooks(listOf(AudiobookEntity(id, id, "", "", "", 0, genre = "", sourceUrl = id)))
                dao.upsertLibraryEntry(id, work, false, 0, 0f)
                dao.insertEdition(EditionEntity("ed-$id", id))
            }
            add("b", "work", "other")
            add("c", "work", "other")
            add("a", "alias", " Key ")
            add("d", "duplicate", " Key ")
            add("e", "blank", "\u2003")
            add("f", "empty", "")
            add("g", "orphan", "lost")
            dao.deleteLibraryEntry("g")

            val all = dao.getAllAudiobooksOnce()
            for (work in listOf("work", "alias", "missing", "")) {
                for (key in listOf("", "\u2003", " Key ", "Key", " key ", "other", "lost")) {
                    val expected = all.filter { it.workId == work || (key.isNotBlank() && it.mergeKey == key) }
                    val actual = dao.getResumeCandidates(work, key.takeIf { it.isNotBlank() })
                    assertEquals(expected.sortedBy { it.id }, actual.sortedBy { it.id })
                }
            }
            assertNull(catalog.resumableLibraryBookForWork("missing", "ed-c", "\u2003"))
            assertNull(catalog.resumableLibraryBookForWork("missing"))
            suspend fun resume(preferred: String) =
                catalog.resumableLibraryBookForWork("work", preferred, " Key ")?.id
            assertEquals("c", resume("ed-c"))
            assertEquals("a", resume("ed-d"))
            dao.savePlaybackProgress(PlaybackProgressEntity("ed-b", "b", lastListenedAt = 10))
            assertEquals("b", resume("ed-c"))
            dao.savePlaybackProgress(PlaybackProgressEntity("ed-a", "a", lastListenedAt = 10))
            assertEquals("a", resume("ed-c"))

            add("Z", "duplicate", " Key ")
            add("A", "alias", " Key ")
            val withTies = dao.getAllAudiobooksOnce()
            for (failed in listOf("a", "A", "missing")) {
                for (key in listOf(" Key ", " key ", "Key", "lost", "other")) {
                    assertEquals(
                        withTies.filter { it.id != failed && it.mergeKey == key },
                        dao.getPlaybackSiblings(key, failed),
                    )
                }
            }
        } finally {
            db.close()
        }
    }
}
