package com.slukhayka.audiobooks.ui

import android.content.ContentProvider
import android.content.ContentValues
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.net.Uri
import android.os.Looper
import android.os.ParcelFileDescriptor
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import com.slukhayka.audiobooks.App
import com.slukhayka.audiobooks.data.db.SourceEntity
import com.slukhayka.audiobooks.data.db.SourceTrackEntity
import com.slukhayka.audiobooks.data.imports.LocalAccessRecovery
import com.slukhayka.audiobooks.testing.TestDataFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver
import java.io.File
import java.io.FileNotFoundException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class MainViewModelLocalAccessTest {
    private class DocumentProvider(private val file: File) : ContentProvider() {
        @Volatile var readable = true
        override fun onCreate() = true
        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
            check(Looper.myLooper() != Looper.getMainLooper()) { "SAF probe ran on main" }
            if (!readable) throw FileNotFoundException("Grant revoked")
            return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        }
        override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
            selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null
        override fun getType(uri: Uri): String = "audio/mpeg"
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
        override fun update(uri: Uri, values: ContentValues?, selection: String?,
            selectionArgs: Array<out String>?) = 0
    }

    private fun awaitState(viewModel: MainViewModel, unreadable: Boolean) {
        val deadline = System.nanoTime() + 5_000_000_000L
        while (System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            if (viewModel.bookLocalAccess.value?.localFilesUnreadable == unreadable) return
            Thread.sleep(10)
        }
        fail("Local access did not become unreadable=$unreadable, state=${viewModel.bookLocalAccess.value}")
    }

    @Test
    fun `resume rechecks unchanged Room rows after grant revocation and restoration`() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<App>()
        val file = File.createTempFile("local-access", ".mp3", app.cacheDir)
        val provider = DocumentProvider(file)
        provider.attachInfo(app, ProviderInfo().apply { authority = "local-access.test" })
        ShadowContentResolver.registerProviderInternal("local-access.test", provider)
        val book = TestDataFactory.dataBooks().first().copy(sourceTreeUri = "content://local-access.test/tree/book")
        val source = SourceEntity("access-source", book.id, type = "local", url = book.sourceTreeUri!!)
        val track = SourceTrackEntity("access-track", source.id, 0,
            url = "content://local-access.test/document/chapter.mp3")
        withContext(Dispatchers.IO) {
            checkNotNull(app.contentResolver.openInputStream(Uri.parse(track.url))).close()
        }
        val dao = app.audiobookDao
        dao.insertAudiobooks(listOf(book))
        dao.insertSources(listOf(source))
        dao.insertTracks(listOf(track))
        val viewModel = MainViewModel(app)
        val collector = viewModel.viewModelScope.launch { viewModel.bookLocalAccess.collect {} }
        try {
            viewModel.selectBook(book.id)
            viewModel.onLocalAccessResumed() // First entry has no preceding pause.
            awaitState(viewModel, false)
            assertFalse(viewModel.bookLocalAccess.value!!.recoverable)
            val storedBook = dao.getAudiobookById(book.id)
            val storedSources = dao.getSourcesForBookSync(book.id)
            val storedTracks = dao.getTracksForSourceSync(source.id)

            // No collector restart or five-second WhileSubscribed timeout.
            viewModel.onLocalAccessPaused()
            provider.readable = false
            viewModel.onLocalAccessResumed()
            awaitState(viewModel, true)
            assertEquals(listOf(LocalAccessRecovery.Action.RESELECT_FILE,
                LocalAccessRecovery.Action.RESELECT_FOLDER,
                LocalAccessRecovery.Action.RESCAN_KNOWN_FOLDER,
                LocalAccessRecovery.Action.SOURCE_WATCH), viewModel.bookLocalAccess.value!!.actions())

            viewModel.onLocalAccessPaused()
            provider.readable = true
            viewModel.onLocalAccessResumed()
            awaitState(viewModel, false)
            assertTrue(viewModel.bookLocalAccess.value!!.actions().isEmpty())
            assertEquals(book.id, viewModel.selectedBookId.value)
            assertEquals(storedBook, dao.getAudiobookById(book.id))
            assertEquals(storedSources, dao.getSourcesForBookSync(book.id))
            assertEquals(storedTracks, dao.getTracksForSourceSync(source.id))
        } finally {
            collector.cancel()
            viewModel.viewModelScope.cancel()
            file.delete()
        }
    }
}
