package com.slukhayka.audiobooks.ui

import com.slukhayka.audiobooks.data.collections.PublishedCollection
import com.slukhayka.audiobooks.data.db.SourceEntity
import com.slukhayka.audiobooks.player.PlaybackStarted
import kotlinx.coroutines.Job
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MainViewModelAuditTest {
    @Test
    fun `a different catalog card cannot start or release the active import`() {
        val slot = DownloadSlot()
        val first = Job()
        val second = Job()
        assertTrue(slot.reserve(first))
        assertFalse(slot.reserve(second))
        slot.release(second) { error("cleared another owner's notification") }
        assertFalse(slot.reserve(second))
        slot.release(first) { assertFalse(slot.reserve(second)) }
        assertTrue(slot.reserve(second))
        slot.release(first) { error("late completion cleared the replacement") }
        assertFalse(slot.reserve(first))
        first.complete()
        second.complete()
    }

    @Test
    fun `catalog verification requires this install and the selected source page`() {
        val source = SourceEntity(id = "row", bookId = "book", type = "provider", url = "page")
        val install = Any()
        val start = PlaybackStarted(
            "book", 0, "track", sourceId = "row", providerId = "provider",
            sourceUrl = "page", catalogInstall = install
        )
        assertTrue(start.matchesCatalogInstall(install, "book", source))
        assertFalse(start.matchesCatalogInstall(Any(), "book", source))
        assertFalse(start.matchesCatalogInstall(install, "other", source))
        assertFalse(start.copy(sourceUrl = "other").matchesCatalogInstall(install, "book", source))
        assertFalse(start.copy(providerId = "other").matchesCatalogInstall(install, "book", source))
    }

    @Test
    fun `fork lookup includes rail and curator and follows the sheet when caches disagree`() {
        val item = PublishedCollection(
            authorId = "curator", collectionId = "id", pseudonym = "name", title = "title",
            description = "", bookIds = listOf("book"), reasons = listOf("why"), publishedAt = 1L
        )
        val list = listOf(item)
        val empty = emptyList<PublishedCollection>()
        assertEquals(item, visibleCollection(item.documentId, list, empty, empty))
        assertEquals(item, visibleCollection(item.documentId, empty, empty, list))
        assertEquals(item, visibleCollection(item.documentId, list, listOf(item.copy(title = "old")), empty))
        assertEquals(item, visibleCollection(item.documentId, empty, empty, empty, list))
        assertNull(visibleCollection("other", list, list, list))
    }
}
