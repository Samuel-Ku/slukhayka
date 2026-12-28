package com.slukhayka.audiobooks.data.listening

import com.slukhayka.audiobooks.data.db.AudiobookDao
import com.slukhayka.audiobooks.data.db.CorrectionEntity
import com.slukhayka.audiobooks.data.imports.ChapterOrder
import kotlinx.coroutines.flow.first
import com.slukhayka.audiobooks.data.db.PlaybackProgressEntity
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import com.slukhayka.audiobooks.data.db.BookmarkEntity
import com.slukhayka.audiobooks.testing.FakeAudiobookDao
import com.slukhayka.audiobooks.testing.TestDataFactory
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Issue #752 — the Listening State seam. The store must not clobber the
 * per-book preferred speed or the completion flag on every progress write,
 * and the manual «Прослухано» mark must set the flag without touching the
 * position. Expected values come from the spec, not from the code.
 */
class ListeningStateStoreTest {

    private val book = TestDataFactory.dataBooks()[0]
    private val dao = FakeAudiobookDao(
        books = TestDataFactory.dataBooks(),
        chapters = TestDataFactory.dataChapters()
    )
    private val store = ListeningStateStore(dao)

    @Test
    fun `progress and bookmarks observe only the requested book and retain their anchors`() = runTest {
        val scoped = ListeningStateStore(object : AudiobookDao by dao {
            override fun observeChapterOrderRows(): Nothing = error("Unexpected library-wide subscription")
        })
        store.updateProgress(book.id, 0, 42L)
        store.addBookmark(BookmarkEntity(bookId = book.id, chapterIndex = 0, chapterTitle = "Глава", timestampSeconds = 12, note = ""))
        val ids = TestDataFactory.chaptersFor(book).map { it.id }
        assertEquals(ids, dao.observeChapterOrderRowsForBook(book.id).first().map { it.chapter.id })
        val progress = scoped.observeProgress(book.id)
        val bookmarks = scoped.observeBookmarks(book.id)
        val saved = progress.first()!!
        val bookmark = bookmarks.first().single()
        val key = ChapterOrder.key(book.id)
        dao.upsertCorrection(CorrectionEntity(key, "FIELD", ChapterOrder.encode(ids.reversed()), updatedAt = 1))
        assertEquals(saved.copy(currentChapterIndex = 2), progress.first())
        assertEquals(bookmark.copy(chapterIndex = 2), bookmarks.first().single())
        dao.upsertCorrection(CorrectionEntity(key, "FIELD", "!", updatedAt = 2))
        assertEquals(saved, progress.first())
        assertEquals(bookmark, bookmarks.first().single())
    }

    @Test
    fun `confirmed rewind writes one complete row and never clears a newer pause`() = runTest {
        val chapter = TestDataFactory.chaptersFor(book)[0]
        for (marker in listOf(1000L, 2000L)) {
            store.updateProgress(book.id, chapterIndex = 0, positionSeconds = 30L)
            val original = dao.getPlaybackProgressSync(book.id)!!
            dao.savePlaybackProgress(original.copy(
                lastPausedAtEpochMs = marker, preferredSpeed = 1.5f, isCompleted = true))
            val writes = mutableListOf<PlaybackProgressEntity>()
            val recordingDao = object : AudiobookDao by dao {
                override suspend fun savePlaybackProgress(progress: PlaybackProgressEntity) {
                    writes += progress
                    dao.savePlaybackProgress(progress)
                }
                override suspend fun updatePausedAt(bookId: String, pausedAt: Long?) {
                    error("rewind consumption must not use a separate marker update")
                }
            }
            val recordingStore = ListeningStateStore(recordingDao)
            recordingStore.updateProgressForChapter(book.id, chapter.id, 27L,
                consumedPauseAt = 1000L)
            assertEquals("one row write must contain position and marker together", 1, writes.size)
            val committed = writes.single()
            val expectedMarker: Long? = if (marker == 1000L) null else 2000L
            assertEquals(27L, committed.currentPositionSeconds)
            assertEquals(expectedMarker, committed.lastPausedAtEpochMs)
            assertEquals(original.editionId, committed.editionId)
            assertEquals(book.id, committed.bookId)
            assertEquals(0, committed.currentChapterIndex)
            assertEquals(1.5f, committed.preferredSpeed ?: 0f, 0.001f)
            assertTrue(committed.isCompleted)
            val persisted = dao.getPlaybackProgressSync(book.id)!!
            assertEquals(committed, persisted)
        }
    }

    @Test
    fun `pause during a pending checkpoint survives the checkpoint write`() = runTest {
        store.updateProgress(book.id, chapterIndex = 0, positionSeconds = 10L)
        val checkpointRead = CompletableDeferred<Unit>()
        val finishCheckpointRead = CompletableDeferred<Unit>()
        var holdRead = true
        val delayedDao = object : AudiobookDao by dao {
            override suspend fun getPlaybackProgressSyncByEdition(editionId: String): PlaybackProgressEntity? {
                val snapshot = dao.getPlaybackProgressSyncByEdition(editionId)
                if (holdRead) {
                    holdRead = false
                    checkpointRead.complete(Unit)
                    finishCheckpointRead.await()
                }
                return snapshot
            }
        }
        val concurrentStore = ListeningStateStore(delayedDao)
        val checkpoint = launch { concurrentStore.updateProgress(book.id, 0, 15L) }
        checkpointRead.await()
        val pause = launch { concurrentStore.updatePausedAt(book.id, 123_000L) }
        runCurrent()
        finishCheckpointRead.complete(Unit)
        checkpoint.join()
        pause.join()

        val saved = dao.getPlaybackProgressSync(book.id)!!
        assertEquals(15L, saved.currentPositionSeconds)
        assertEquals(123_000L, saved.lastPausedAtEpochMs)
    }

    @Test
    fun `saving progress preserves the book's preferred speed`() = runTest {
        store.updateProgress(book.id, chapterIndex = 0, positionSeconds = 10L)
        // Seed the preference the way a real save (or an earlier session)
        // leaves it: on the Listening State row itself.
        val seeded = dao.getPlaybackProgressSync(book.id)!!
        dao.savePlaybackProgress(seeded.copy(preferredSpeed = 1.5f))

        store.updateProgress(book.id, chapterIndex = 1, positionSeconds = 60L)

        val row = dao.getPlaybackProgressSync(book.id)
        assertEquals(1.5f, row?.preferredSpeed ?: 0f, 0.001f)
        assertEquals(60L, row?.currentPositionSeconds)
    }

    @Test
    fun `saving progress preserves completion`() = runTest {
        store.setCompleted(book.id, true)

        store.updateProgress(book.id, chapterIndex = 1, positionSeconds = 60L)

        assertTrue(dao.getPlaybackProgressSync(book.id)?.isCompleted == true)
    }

    @Test
    fun `marking listened sets the flag and keeps the position`() = runTest {
        store.updateProgress(book.id, chapterIndex = 1, positionSeconds = 120L)

        store.setCompleted(book.id, true)

        val marked = dao.getPlaybackProgressSync(book.id)
        assertTrue(marked?.isCompleted == true)
        assertEquals(120L, marked?.currentPositionSeconds)

        store.setCompleted(book.id, false)
        assertFalse(dao.getPlaybackProgressSync(book.id)?.isCompleted == true)
    }

    @Test
    fun `marking listened works before any progress exists`() = runTest {
        store.setCompleted(book.id, true)

        assertTrue(dao.getPlaybackProgressSync(book.id)?.isCompleted == true)
    }

    @Test
    fun `explicit chapter anchor from another book cannot create a mixed bookmark`() = runTest {
        val otherBook = TestDataFactory.dataBooks().first { it.id != book.id }
        val foreignChapter = TestDataFactory.chaptersFor(otherBook)[1]
        val bookmark = BookmarkEntity(
            bookId = book.id,
            chapterIndex = foreignChapter.chapterIndex,
            chapterTitle = foreignChapter.title,
            timestampSeconds = 2400L,
            note = ""
        )

        store.addBookmark(bookmark, chapterId = foreignChapter.id)

        assertTrue(dao.getBookmarksForBookSync(book.id).isEmpty())
        assertTrue(dao.getBookmarksForBookSync(otherBook.id).isEmpty())
    }

    @Test
    fun `explicit chapter anchor preserves selected book chapter and timestamp`() = runTest {
        val chapter = TestDataFactory.chaptersFor(book)[1]
        val bookmark = BookmarkEntity(
            bookId = book.id,
            // A stale display index must not override the explicit chapter.
            chapterIndex = 0,
            chapterTitle = chapter.title,
            timestampSeconds = 83L,
            note = "Місце"
        )

        store.addBookmark(bookmark, chapterId = chapter.id)

        val saved = dao.getBookmarksForBookSync(book.id).single()
        assertEquals(book.id, saved.bookId)
        assertEquals(chapter.chapterIndex, saved.chapterIndex)
        assertEquals(chapter.title, saved.chapterTitle)
        assertEquals(83L, saved.timestampSeconds)
        assertEquals(chapter.id, store.chapterIdForBookmark(saved))
    }


    @Test
    fun `conditional remote apply preserves a checkpoint saved since the pull snapshot`() = runTest {
        store.updateProgress(book.id, 0, 10L)
        val expected = dao.getPlaybackProgressSync(book.id)!!
        val remote = RemoteListeningState(expected.editionId, 0, 500L, false, 1f, 7_000L)
        store.updateProgress(book.id, 0, 120L)
        assertFalse(store.applyRemoteProgressIfUnchanged(book.id, remote, expected, { true }, 99L))
        assertEquals(120L, dao.getPlaybackProgressSync(book.id)!!.currentPositionSeconds)
        val latest = dao.getPlaybackProgressSync(book.id)!!
        assertFalse(store.applyRemoteProgressIfUnchanged(book.id, remote, latest, { false }, 99L))
        assertEquals(latest, dao.getPlaybackProgressSync(book.id))
        assertTrue(store.applyRemoteProgressIfUnchanged(book.id, remote, latest, { true }, 99L))
        assertEquals(500L, dao.getPlaybackProgressSync(book.id)!!.currentPositionSeconds)
    }

    @Test
    fun `conditional remote apply checks the watermark guard after its suspended row read`() = runTest {
        store.updateProgress(book.id, 0, 10L)
        val expected = dao.getPlaybackProgressSync(book.id)!!
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var armed = true
        var current = true
        val delayedDao = object : AudiobookDao by dao {
            override suspend fun getPlaybackProgressSyncByEdition(editionId: String): PlaybackProgressEntity? {
                val row = dao.getPlaybackProgressSyncByEdition(editionId)
                if (armed) {
                    armed = false
                    entered.complete(Unit)
                    release.await()
                }
                return row
            }
        }
        val conditionalStore = ListeningStateStore(delayedDao)
        val remote = RemoteListeningState(expected.editionId, 0, 500L, false, 1f, 7_000L)
        var applied = true
        val pull = launch {
            applied = conditionalStore.applyRemoteProgressIfUnchanged(book.id, remote, expected, { current }, 99L)
        }
        entered.await()
        current = false
        release.complete(Unit)
        pull.join()
        assertFalse(applied)
        assertEquals(expected, dao.getPlaybackProgressSync(book.id))
    }

    @Test
    fun `conditional remote apply does not wait behind an in flight local checkpoint`() = runTest {
        store.updateProgress(book.id, 0, 10L)
        val expected = dao.getPlaybackProgressSync(book.id)!!
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var armed = true
        val delayedDao = object : AudiobookDao by dao {
            override suspend fun getPlaybackProgressSyncByEdition(editionId: String): PlaybackProgressEntity? {
                val row = dao.getPlaybackProgressSyncByEdition(editionId)
                if (armed) {
                    armed = false
                    entered.complete(Unit)
                    release.await()
                }
                return row
            }
        }
        val conditionalStore = ListeningStateStore(delayedDao)
        val checkpoint = launch { conditionalStore.updateProgress(book.id, 0, 120L) }
        entered.await()
        val remote = RemoteListeningState(expected.editionId, 0, 500L, false, 1f, 7_000L)
        assertFalse(conditionalStore.applyRemoteProgressIfUnchanged(book.id, remote, expected, { true }, 99L))
        release.complete(Unit)
        checkpoint.join()
        assertEquals(120L, dao.getPlaybackProgressSync(book.id)!!.currentPositionSeconds)
    }

}
