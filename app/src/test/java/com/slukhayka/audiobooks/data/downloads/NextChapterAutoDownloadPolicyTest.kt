package com.slukhayka.audiobooks.data.downloads

import com.slukhayka.audiobooks.data.db.ChapterEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** #2062 — pure next-chapter and Wi-Fi eligibility policy. */
class NextChapterAutoDownloadPolicyTest {

    private fun chapters(count: Int) = (0 until count).map { index ->
        ChapterEntity(
            id = "ch-$index",
            bookId = "book",
            chapterIndex = index,
            title = "Chapter ${index + 1}",
            durationSeconds = 60L,
            editionId = "edition"
        )
    }

    private val wifi = AutoDownloadNetwork(wifi = true, metered = false, validated = true)

    @Test
    fun `next chapter follows only the chapter actually playing`() {
        val list = chapters(3)
        assertEquals("ch-1", NextChapterAutoDownloadPolicy.nextChapterId(list, 0))
        assertEquals("ch-2", NextChapterAutoDownloadPolicy.nextChapterId(list, 1))
        assertNull("last chapter has no next chapter", NextChapterAutoDownloadPolicy.nextChapterId(list, 2))
        assertNull("out of range has no next chapter", NextChapterAutoDownloadPolicy.nextChapterId(list, -1))
        assertNull("out of range has no next chapter", NextChapterAutoDownloadPolicy.nextChapterId(list, 29))
    }

    @Test
    fun `network allows only validated unmetered wifi`() {
        assertTrue(NextChapterAutoDownloadPolicy.networkAllows(wifi))
        assertFalse(NextChapterAutoDownloadPolicy.networkAllows(wifi.copy(wifi = false)))
        assertFalse("metered Wi-Fi is not allowed", NextChapterAutoDownloadPolicy.networkAllows(wifi.copy(metered = true)))
        assertFalse("unvalidated Wi-Fi is not allowed", NextChapterAutoDownloadPolicy.networkAllows(wifi.copy(validated = false)))
        assertFalse("no active network is not allowed", NextChapterAutoDownloadPolicy.networkAllows(null))
    }

    @Test
    fun `trigger needs opt in, matching playing chapter, and allowed wifi`() {
        val list = chapters(3)
        assertEquals(
            "ch-1",
            NextChapterAutoDownloadPolicy.triggerChapterId(list, 0, "ch-0", enabled = true, network = wifi)
        )
        assertNull(
            "default off must not trigger",
            NextChapterAutoDownloadPolicy.triggerChapterId(list, 0, "ch-0", enabled = false, network = wifi)
        )
        assertNull(
            "no allowed Wi-Fi must not trigger",
            NextChapterAutoDownloadPolicy.triggerChapterId(
                list, 0, "ch-0", enabled = true,
                network = wifi.copy(metered = true)
            )
        )
        assertNull(
            "a stale playback event for another chapter must not trigger",
            NextChapterAutoDownloadPolicy.triggerChapterId(list, 0, "ch-9", enabled = true, network = wifi)
        )
        assertNull(
            "the last chapter must not trigger",
            NextChapterAutoDownloadPolicy.triggerChapterId(list, 2, "ch-2", enabled = true, network = wifi)
        )
    }
}
