package com.slukhayka.audiobooks.data.downloads

import com.slukhayka.audiobooks.data.adoptSharedAudio
import com.slukhayka.audiobooks.data.catalog.SourceCatalog
import com.slukhayka.audiobooks.data.db.AudiobookDao
import com.slukhayka.audiobooks.data.db.SourceEntity
import com.slukhayka.audiobooks.data.db.SourceTrackEntity
import com.slukhayka.audiobooks.data.entries.LibraryEntries
import com.slukhayka.audiobooks.data.imports.LibraryImport
import com.slukhayka.audiobooks.testing.FakeAudiobookDao
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SharedAudioOwnershipTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun `a URL reuse cannot adopt the last copy during chapter removal`() = runBlocking {
        race(hash = false, deleteEntry = false)
    }

    @Test
    fun `a hash match cannot adopt a file being unlinked by library deletion`() = runBlocking {
        race(hash = true, deleteEntry = true)
    }

    private suspend fun race(hash: Boolean, deleteEntry: Boolean) = withTimeout(10_000) {
        val dao = FakeAudiobookDao()
        val file = folder.newFile("shared.mp3").apply { writeBytes(ByteArray(1024)) }
        val original = SourceTrackEntity(
            "track-a", "a", 0, "https://example.org/shared.mp3",
            localFilePath = file.absolutePath, isDownloaded = true, contentHash = "shared"
        )
        val target = SourceTrackEntity("track-b", "b", 0, if (hash) "https://example.org/copy" else original.url)
        dao.insertSources(listOf("a", "b").map { SourceEntity(it, it, type = "web", url = "https://example.org/$it") })
        dao.insertSourceTrackRows(listOf(original, target))
        val candidate = requireNotNull(if (hash) dao.getTrackByContentHash("shared") else dao.getDownloadedTrackByUrl(target.url))

        val lookedUp = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val removing = object : AudiobookDao by dao {
            override suspend fun getTracksByFilePath(path: String): List<SourceTrackEntity> {
                val owners = dao.getTracksByFilePath(path)
                lookedUp.complete(Unit)
                release.await()
                return owners
            }
        }
        coroutineScope {
            val deletion = async {
                if (deleteEntry) LibraryEntries(removing, emptyList()).deleteBook("a")
                else {
                    val imports = LibraryImport(removing, null, emptyList())
                    val catalog = SourceCatalog(removing, emptyList(), imports)
                    OfflineDownloads(removing, null, catalog).removeChapterDownload("a", 0)
                }
            }
            lookedUp.await()
            // The fake DAO never suspends. Run the competing writer to its first suspension.
            val adoption = async(start = CoroutineStart.UNDISPATCHED) {
                dao.adoptSharedAudio(target, candidate) {}
            }
            val waitedForRelease = !adoption.isCompleted
            release.complete(Unit)
            assertTrue("adoption must wait until the owner finishes releasing the file", waitedForRelease)
            deletion.await()
            assertFalse(adoption.await())
        }
        assertFalse(file.exists())
        assertFalse(requireNotNull(dao.getTrackById(target.id)).isDownloaded)
        assertTrue(dao.getTracksByFilePath(file.absolutePath).isEmpty())
    }

    @Test
    fun `cancelled ownership transition neither commits nor publishes`() = runBlocking {
        val dao = FakeAudiobookDao()
        val file = folder.newFile("shared-cancel.mp3").apply { writeBytes(ByteArray(1024)) }
        val original = SourceTrackEntity(
            "track-a", "a", 0, "https://example.org/shared.mp3",
            localFilePath = file.absolutePath, isDownloaded = true, contentHash = "shared"
        )
        val target = SourceTrackEntity("track-b", "b", 0, "https://example.org/copy")
        dao.insertSources(listOf("a", "b").map { SourceEntity(it, it, type = "web", url = "https://example.org/$it") })
        dao.insertSourceTrackRows(listOf(original, target))
        val candidate = requireNotNull(dao.getTrackById(original.id))
        var published: String? = null

        try {
            dao.adoptSharedAudio(target, candidate, afterCommit = { published = it }) {
                throw CancellationException("cancelled before commit")
            }
            fail("cancellation must propagate")
        } catch (_: CancellationException) {
            // expected
        }

        assertNull("cancelled transition must not publish a hint", published)
        assertFalse(requireNotNull(dao.getTrackById(target.id)).isDownloaded)
        assertTrue(file.exists())
    }
}
