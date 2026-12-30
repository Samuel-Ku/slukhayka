package com.slukhayka.audiobooks.data.duration

import com.slukhayka.audiobooks.data.db.AudiobookDao
import com.slukhayka.audiobooks.data.db.ChapterEntity
import com.slukhayka.audiobooks.data.db.SourceEntity
import com.slukhayka.audiobooks.data.db.SourceTrackEntity
import com.slukhayka.audiobooks.testing.FakeAudiobookDao
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * #528 — the pass repairs what is already poisoned, exactly once.
 *
 * The book below is the observed shape: fifteen chapters all carrying the
 * interstitial's 52 s, over fifteen DISTINCT files.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class, sdk = [36])
class ChapterDurationRepairTest {

    private val editionId = "edition-1"

    private fun chapters() = (0 until 15).map { index ->
        ChapterEntity(
            id = "chapter-$index",
            bookId = "book-1",
            chapterIndex = index,
            title = "Розділ ${index + 1}",
            durationSeconds = 52L,
            editionId = editionId
        )
    }

    private fun tracks() = (0 until 15).map { index ->
        SourceTrackEntity(
            id = "soundbooks-${editionId}_tr_${index + 1}",
            sourceId = "soundbooks-$editionId",
            trackIndex = index,
            url = "https://arch.sound-books.net/4111/track-$index.mp3"
        )
    }

    @Test
    fun `resets the poisoned book once and then does nothing`() = runTest {
        val dao = FakeAudiobookDao(chapters = chapters())
        dao.insertSources(listOf(SourceEntity("soundbooks-$editionId", "book-1", editionId, "soundbooks", "https://a")))
        dao.insertTracks(tracks())
        val repair = ChapterDurationRepair(dao)

        assertEquals("first pass repairs every poisoned chapter", 15, repair.runOnce())
        assertEquals("second pass is a no-op", 0, repair.runOnce())
    }

    @Test
    fun `counts tracks only for candidates and resets only the repeated chapters on distinct files`() = runTest {
        fun book(id: String, vararg durations: Long) = durations.mapIndexed { index, duration ->
            ChapterEntity("$id-$index", id, index, "Розділ $index", duration, id)
        }

        val untouched = book("varied", 300, 301, 302) + book("unknown", 0, 0, 0) +
            book("twice", 52, 52, 600) + book("shared", 52, 52, 52)
        val mixed = book("mixed", 52, 3188, 52, 0, 52)
        val fake = FakeAudiobookDao(chapters = untouched + mixed)
        val counted = mutableListOf<String>()
        val dao = object : AudiobookDao by fake {
            override suspend fun countDistinctTracksForEdition(editionId: String): Int {
                counted += editionId
                return if (editionId == "shared") 1 else 3
            }
        }

        val repair = ChapterDurationRepair(dao)
        assertEquals(3, repair.runOnce())
        assertEquals(listOf("mixed", "shared"), counted.sorted())
        val expected = untouched + book("mixed", 0, 3188, 0, 0, 0)
        assertEquals(expected.sortedBy { it.id }, dao.getAllChaptersOnce().sortedBy { it.id })

        counted.clear()
        assertEquals(0, repair.runOnce())
        assertEquals(listOf("shared"), counted)
    }

    @Test
    fun `an honest book is left untouched`() = runTest {
        val dao = FakeAudiobookDao(
            chapters = listOf(
                ChapterEntity("c0", "book-2", 0, "Розділ 1", 1701L, editionId),
                ChapterEntity("c1", "book-2", 1, "Розділ 2", 1200L, editionId)
            )
        )
        dao.insertSources(listOf(SourceEntity("soundbooks-$editionId", "book-2", editionId, "soundbooks", "https://a")))
        dao.insertTracks(
            listOf(
                SourceTrackEntity("soundbooks-${editionId}_tr_1", "soundbooks-$editionId", 0, "https://a/1.mp3"),
                SourceTrackEntity("soundbooks-${editionId}_tr_2", "soundbooks-$editionId", 1, "https://a/2.mp3")
            )
        )
        assertEquals(0, ChapterDurationRepair(dao).runOnce())
    }
}
