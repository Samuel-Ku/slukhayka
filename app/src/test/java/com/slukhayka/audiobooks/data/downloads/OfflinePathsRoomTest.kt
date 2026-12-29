package com.slukhayka.audiobooks.data.downloads

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.slukhayka.audiobooks.data.catalog.SourceCatalog
import com.slukhayka.audiobooks.data.db.AudiobookDatabase
import com.slukhayka.audiobooks.data.db.AudiobookEntity
import com.slukhayka.audiobooks.data.db.SourceEntity
import com.slukhayka.audiobooks.data.db.SourceTrackEntity
import com.slukhayka.audiobooks.data.imports.LibraryImport
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class OfflinePathsRoomTest {
    @get:Rule val temp = TemporaryFolder()

    @Test
    fun candidatesAndWholeSourcesMatchFullLibraryScan() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(), AudiobookDatabase::class.java
        ).allowMainThreadQueries().build()
        try {
            val dao = db.audiobookDao()
            val import = LibraryImport(dao, context = null, sourceAdapters = emptyList())
            val downloads = OfflineDownloads(dao, sourceCatalog = SourceCatalog(dao, emptyList(), import))
            val good = temp.newFile().apply { writeText("x") }
            val paths = listOf(null, good.path, temp.newFile().path, temp.root.path, File(temp.root, "gone").path)
            val books = paths.indices.flatMap { i -> paths.indices.map { j -> "$i-$j" } }
            dao.insertAudiobooks((books + "merged" + "empty").map {
                AudiobookEntity(id = it, title = it, author = "", narrator = "", description = "",
                    coverDrawableRes = 0, genre = "", sourceUrl = "")
            })
            fun source(id: String, book: String = id) = SourceEntity(id, book, type = "local", url = "")
            dao.insertSources(books.map { source(it) } + listOf(
                source("left", "merged"), source("right", "merged"), source("orphan")
            ))
            fun track(id: String, index: Int, path: String?) =
                SourceTrackEntity("$id/$index", id, index, "", localFilePath = path)
            dao.insertTracks(books.flatMap { id ->
                id.split("-").mapIndexed { index, value -> track(id, index, paths[value.toInt()]) }
            } + listOf(
                track("left", 0, null), track("left", 1, good.path), track("right", 0, good.path),
                track("orphan", 0, good.path), track("no-source", 0, good.path)
            ))
            assertEquals((books - "0-0" + "merged").sorted(), dao.bookIdsWithLocalPaths().sorted())
            val expected = dao.getAllAudiobooksOnce().filter { book ->
                dao.getTracksForBookSync(book.id).groupBy { it.sourceId }.values.any { tracks ->
                    tracks.all { track ->
                        track.localFilePath?.let { File(it).run { isFile && length() > 0 } } == true
                    }
                }
            }.map { it.id }.toSet()
            assertEquals(setOf("1-1", "merged"), expected)
            assertEquals(expected, downloads.bookIdsOnDevice())
            good.writeBytes(byteArrayOf())
            assertEquals(emptySet<String>(), downloads.bookIdsOnDevice())
        } finally {
            db.close()
        }
    }
}
