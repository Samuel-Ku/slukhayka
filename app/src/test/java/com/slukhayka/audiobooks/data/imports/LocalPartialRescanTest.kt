package com.slukhayka.audiobooks.data.imports

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.pm.ProviderInfo
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.slukhayka.audiobooks.data.db.AudiobookDatabase
import com.slukhayka.audiobooks.data.listening.ListeningStateStore
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = android.app.Application::class)
class LocalPartialRescanTest {
    private class Documents(private val appContext: Context) : ContentProvider() {
        var visible = setOf("one", "two", "three")
        var partial = emptySet<String>()
        val opened = mutableMapOf<String, Int>()
        val modified = mutableMapOf<String, Long>()
        private val files = mutableMapOf<String, File>()
        private val names = mapOf("root" to "Books", "book" to "Кобзар", "one" to "01.mp3",
            "two" to "02.mp3", "three" to "03.mp3", "four" to "04.mp3")
        override fun onCreate() = true
        override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
            selectionArgs: Array<out String>?, sortOrder: String?): MatrixCursor {
            val id = DocumentsContract.getDocumentId(uri)
            val ids = if (uri.lastPathSegment == "children") {
                if (id == "root") listOf("book") else visible.sorted()
            } else listOf(id)
            val columns = projection ?: arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_MIME_TYPE)
            return MatrixCursor(columns).apply {
                ids.forEach { document -> addRow(columns.map { column -> when (column) {
                    DocumentsContract.Document.COLUMN_DOCUMENT_ID -> document
                    DocumentsContract.Document.COLUMN_DISPLAY_NAME -> names.getValue(document)
                    DocumentsContract.Document.COLUMN_MIME_TYPE -> mime(document)
                    DocumentsContract.Document.COLUMN_FLAGS -> if (document in partial) DocumentsContract.Document.FLAG_PARTIAL else 0
                    DocumentsContract.Document.COLUMN_SIZE -> 32L
                    DocumentsContract.Document.COLUMN_LAST_MODIFIED -> modified[document] ?: 1L
                    else -> null
                } }.toTypedArray()) }
            }
        }
        private fun mime(id: String) = if (id == "root" || id == "book")
            DocumentsContract.Document.MIME_TYPE_DIR else "audio/mpeg"
        override fun getType(uri: Uri): String = mime(DocumentsContract.getDocumentId(uri))
        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
            val id = DocumentsContract.getDocumentId(uri)
            check(id !in partial) { "unfinished document must never be opened" }
            opened[id] = opened.getOrDefault(id, 0) + 1
            val file = files.getOrPut(id) {
                File.createTempFile("partial-rescan-$id", ".mp3", appContext.cacheDir).apply {
                    writeBytes(ByteArray(32) { id.sumOf { letter -> letter.code }.toByte() })
                }
            }
            return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        }
        fun closeFiles() { files.values.forEach { it.delete() } }
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
        override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0
    }

    @Test fun `mixed SAF scan skips partial bytes but still reports a deleted file and appends ready audio`() = runBlocking {
        scenario(withReadyNeighbour = true)
    }

    @Test fun `partial only SAF scan still reports a different deleted file`() = runBlocking {
        scenario(withReadyNeighbour = false)
    }

    @Test fun `partial document returns ready without reporting deletion or losing progress`() = runBlocking {
        scenario(withReadyNeighbour = false, deleteSecond = false)
    }

    @Test fun `actual deletion without partial documents is still reported`() = runBlocking {
        scenario(withReadyNeighbour = false, partialFirst = false)
    }

    private suspend fun scenario(
        withReadyNeighbour: Boolean,
        deleteSecond: Boolean = true,
        partialFirst: Boolean = true
    ) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val provider = Documents(context)
        if (!withReadyNeighbour) provider.visible = setOf("one", "two")
        provider.attachInfo(context, ProviderInfo().apply { authority = "partial-rescan" })
        ShadowContentResolver.registerProviderInternal("partial-rescan", provider)
        val tree = Uri.parse("content://partial-rescan/tree/root")
        val db = Room.inMemoryDatabaseBuilder(context, AudiobookDatabase::class.java).allowMainThreadQueries().build()
        try {
            val dao = db.audiobookDao()
            val imports = LibraryImport(dao, context, emptyList())
            assertEquals(1, imports.importLocalAudioFolder(tree).booksImported)
            val book = dao.getAllAudiobooksOnce().single()
            ListeningStateStore(dao).updateProgress(book.id, 1, 17L)
            val progress = dao.getPlaybackProgressSync(book.id)
            val before = dao.getChapterPlaybackSnapshot(book.id)
            val readsBefore = provider.opened["one"]
            provider.partial = if (partialFirst) setOf("one") else emptySet()
            provider.visible = (if (withReadyNeighbour) setOf("one", "three", "four") else setOf("one")) +
                (if (deleteSecond) emptySet() else setOf("two"))
            val report = imports.rescanLocalFolder(tree.toString())
            assertEquals("only an actually removed document is missing", if (deleteSecond) 1 else 0, report.missingFiles)
            assertEquals(if (partialFirst) 1 else 0, report.skippedFiles)
            assertEquals(if (withReadyNeighbour) 1 else 0, report.newChapters)
            assertEquals(0, report.newBooks)
            assertEquals(readsBefore, provider.opened["one"])
            assertEquals(progress, dao.getPlaybackProgressSync(book.id))
            val after = dao.getChapterPlaybackSnapshot(book.id)
            assertEquals(before.chapters, after.chapters.take(before.chapters.size))
            assertEquals(before.tracks, after.tracks.take(before.tracks.size))
            provider.partial = emptySet()
            provider.modified["one"] = 2L
            val ready = imports.rescanLocalFolder(tree.toString())
            assertEquals(if (deleteSecond) 1 else 0, ready.missingFiles)
            assertEquals(0, ready.skippedFiles)
            assertEquals(0, ready.newChapters)
            assertTrue(provider.opened.getValue("one") > (readsBefore ?: 0))
            assertEquals(progress, dao.getPlaybackProgressSync(book.id))
            val restored = dao.getChapterPlaybackSnapshot(book.id)
            assertEquals(after.chapters, restored.chapters)
            assertEquals(after.tracks, restored.tracks)
            assertEquals(before.sources.map { it.id }, restored.sources.map { it.id })
            assertTrue(restored.tracks.all { it.localFilePath == null && it.url.startsWith("content://") })
        } finally {
            db.close()
            provider.closeFiles()
        }
    }
}
