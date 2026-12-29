package com.slukhayka.audiobooks.data.entries

import com.slukhayka.audiobooks.data.db.SourceEntity
import com.slukhayka.audiobooks.data.db.SourceTrackEntity
import com.slukhayka.audiobooks.testing.FakeAudiobookDao
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LibraryEntriesSharedFileTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun `only the last book deletes shared audio`() = runBlocking {
        val dao = FakeAudiobookDao()
        val entries = LibraryEntries(dao, emptyList())
        val file = folder.newFile("shared.mp3")
        file.writeText("audio")
        for (id in listOf("one", "two")) {
            dao.insertSources(listOf(SourceEntity(id = id, bookId = id, type = "web", url = "https://example.org")))
            dao.insertSourceTrackRows(
                listOf(
                    SourceTrackEntity(
                        id = "track-$id", sourceId = id, trackIndex = 0, url = "https://example.org/shared.mp3",
                        localFilePath = file.absolutePath, isDownloaded = true
                    )
                )
            )
        }

        entries.deleteBook("one")
        assertEquals("audio", file.readText())
        assertEquals("track-two", dao.getTracksByFilePath(file.absolutePath).single().id)
        entries.deleteBook("two")
        assertFalse(file.exists())
    }
}
