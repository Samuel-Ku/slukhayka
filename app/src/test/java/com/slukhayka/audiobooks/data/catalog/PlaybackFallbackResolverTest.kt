package com.slukhayka.audiobooks.data.catalog

import com.slukhayka.audiobooks.data.db.AudiobookEntity
import com.slukhayka.audiobooks.data.db.BookRow
import com.slukhayka.audiobooks.data.db.ChapterEntity
import com.slukhayka.audiobooks.data.db.SourceTrackEntity
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * #504 — the same-narration direct fallback: the resolver proves the SAME
 * real narration AND the SAME chapter slicing before handing the player a
 * chapter URL. Anything unprovable (blank narrator, mismatched slicing,
 * refused/failed/non-direct source, blank mergeKey) resolves to null, and
 * chapter-list resolutions stay bounded.
 */
class PlaybackFallbackResolverTest {

    @Test
    fun `another source of the same Edition works without a known narrator or a second card`() = runTest {
        val resolver = PlaybackFallbackResolver(
            siblingsFor = { _, _ -> error("No library-wide lookup for an existing Edition source") },
            chaptersFor = { error("No network resolution") },
            sameEditionChapters = { listOf(chapters("self", "sluhayua", 1, "sluhay.com.ua")) },
        )
        val match = resolver.resolve(book(narrator = ""), 1, 0, "soundbooks")
        assertEquals("sluhayua", match?.sourceId)
        assertEquals("https://sluhay.com.ua/audio/0.mp3", match?.url)
        assertNull("same Edition already supplies chapter alignment", match?.chapterDurationsSeconds)
    }

    @Test
    fun `a by-reference local chapter is a valid same-narration fallback`() = runTest {
        val local = listOf(
            SourceCatalog.PlayableChapter(
                chapter = ChapterEntity(
                    id = "self-ch0",
                    bookId = "self",
                    chapterIndex = 0,
                    title = "Розділ 1",
                    durationSeconds = 60L,
                ),
                track = SourceTrackEntity(
                    id = "local_tr_1",
                    sourceId = "local",
                    trackIndex = 0,
                    url = "content://tree/books/0.mp3",
                    localFilePath = null,
                    isDownloaded = true,
                ),
                sourceId = "local",
            )
        )
        val resolver = PlaybackFallbackResolver(
            siblingsFor = { _, _ -> error("No library-wide lookup for an existing Edition source") },
            chaptersFor = { error("No network resolution") },
            sameEditionChapters = { listOf(local) },
        )

        val match = resolver.resolve(book(), 1, 0, "soundbooks")

        assertEquals("local", match?.sourceId)
        assertEquals("content://tree/books/0.mp3", match?.url)
        assertNull("ADR-0061: копії немає — адреса і є локатором", match?.localFilePath)
    }

    @Test
    fun `same Edition candidates cannot return the failed source a refusal or the notice`() = runTest {
        val notice = chapters("self", "audiobookmp3", 1, "example.com").map {
            it.copy(track = it.track!!.copy(url = "https://reasd.org/notice/4read-notice.mp3"))
        }
        val resolver = PlaybackFallbackResolver(
            siblingsFor = { _, _ -> emptyList() }, chaptersFor = { emptyList() },
            refusedSourceIds = { setOf("sluhayua") },
            sameEditionChapters = {
                listOf(
                    chapters("self", "soundbooks", 1, "sound-books.net"),
                    chapters("self", "sluhayua", 1, "sluhay.com.ua"),
                    chapters("self", "4read", 1, "reasd.org"),
                    notice,
                )
            },
        )
        assertNull(resolver.resolve(book(), 1, 0, "soundbooks"))
    }

    @Test
    fun `a refused audio host cannot hide behind an allowed source or its local copy`() = runTest {
        val local = kotlin.io.path.createTempFile("refused-audio", ".mp3").toFile()
        try {
            local.writeBytes(byteArrayOf(1, 2, 3))
            for (url in listOf("https://reasd.org/notice/4read-notice.mp3", "https://cdn.4read.org/book.mp3")) {
                val denied = chapters("self", "soundbooks", 1, "example.org").map {
                    it.copy(track = it.track!!.copy(url = url, localFilePath = local.absolutePath))
                }
                val resolver = PlaybackFallbackResolver(
                    siblingsFor = { _, _ -> emptyList() }, chaptersFor = { emptyList() },
                    sameEditionChapters = { listOf(denied) },
                )
                assertNull(resolver.resolve(book(), 1, 0, "audiobookmp3"))
            }
        } finally { local.delete() }
    }

    @Test
    fun `a catalog card cannot disguise its refused physical source`() = runTest {
        val f = Fixture(
            books = listOf(row("sb", "sound-books.net")),
            playable = mapOf("sb" to chapters("sb", "sluhayua", 3, "sluhay.com.ua")),
            refused = setOf("sluhayua"),
        )
        assertNull(f.resolver().resolve(book(), 3, 0, "4read"))
    }

    @Test
    fun `a refusal made during resolution is respected`() = runTest {
        var refused = emptySet<String>()
        val resolver = PlaybackFallbackResolver(
            siblingsFor = { _, _ -> listOf(row("sb", "sound-books.net")) },
            chaptersFor = {
                refused = setOf("soundbooks")
                chapters("sb", "soundbooks", 3, "sound-books.net")
            },
            refusedSourceIds = { refused },
        )
        assertNull(resolver.resolve(book(), 3, 0, "4read"))
    }

    @Test
    fun `slow failures try distinct editions on one source in order and stop after three attempts`() = runTest {
        val calls = mutableListOf<String>()
        val resolver = PlaybackFallbackResolver(
            siblingsFor = { key, failed ->
                assertEquals("mk1", key)
                assertEquals("self", failed)
                listOf("z", "a", "b", "c").map { row(it, "sound-books.net") }
            },
            chaptersFor = { id ->
                calls += id
                kotlinx.coroutines.delay(500)
                throw java.io.IOException("offline")
            },
        )
        assertNull(resolver.resolve(book(), 3, 0, "4read"))
        assertEquals(listOf("z", "a", "b"), calls)
    }

    @Test
    fun `cancellation stops before trying another sibling`() = runTest {
        var calls = 0
        val resolver = PlaybackFallbackResolver(
            siblingsFor = { _, _ -> listOf(row("z", "sound-books.net"), row("a", "sound-books.net")) },
            chaptersFor = {
                calls++
                throw kotlinx.coroutines.CancellationException()
            },
        )
        try {
            resolver.resolve(book(), 3, 0, "4read")
            error("Cancellation swallowed")
        } catch (_: kotlinx.coroutines.CancellationException) {
            assertEquals(1, calls)
        }
    }

    private fun row(
        id: String,
        sourceHost: String,
        narrator: String = "Диктор",
        totalChapters: Int = 3,
        mergeKey: String? = "mk1",
    ) = BookRow(
        id = id,
        title = "Книга",
        author = "Автор",
        narrator = narrator,
        description = "",
        coverDrawableRes = 0,
        genre = "",
        sourceUrl = "https://$sourceHost/book",
        totalChapters = totalChapters,
        mergeKey = mergeKey,
        language = "uk",
    )

    private fun book(narrator: String = "Диктор", mergeKey: String = "mk1") =
        AudiobookEntity(
            id = "self",
            title = "Книга",
            author = "Автор",
            narrator = narrator,
            description = "",
            coverDrawableRes = 0,
            genre = "",
            sourceUrl = "https://4read.org/self",
        ).also { it.mergeKey = mergeKey; it.language = "uk" }

    private fun chapters(bookId: String, sourceId: String, count: Int, host: String) =
        (0 until count).map { i ->
            SourceCatalog.PlayableChapter(
                chapter = ChapterEntity(
                    id = "$bookId-ch$i",
                    bookId = bookId,
                    chapterIndex = i,
                    title = "Розділ ${i + 1}",
                    durationSeconds = 60L,
                ),
                track = SourceTrackEntity(
                    id = "${sourceId}_tr_${i + 1}",
                    sourceId = sourceId,
                    trackIndex = i,
                    url = "https://$host/audio/$i.mp3",
                ),
                sourceId = sourceId,
            )
        }

    private class Fixture(
        val books: List<BookRow>,
        val playable: Map<String, List<SourceCatalog.PlayableChapter>>,
        val refused: Set<String> = emptySet(),
    ) {
        var resolutions = 0
        fun resolver(maxResolutions: Int = 3) = PlaybackFallbackResolver(
            siblingsFor = { key, failed -> books.filter { it.mergeKey == key && it.id != failed } },
            chaptersFor = { id ->
                resolutions++
                playable[id] ?: emptyList()
            },
            refusedSourceIds = { refused },
            maxResolutions = maxResolutions,
        )
    }

    @Test
    fun `same narration and same slicing resolves the same chapter`() = runTest {
        val f = Fixture(
            books = listOf(row("sb", "sound-books.net")),
            playable = mapOf("sb" to chapters("sb", "soundbooks", 3, "sound-books.net")),
        )
        val match = f.resolver().resolve(book(), chapterCount = 3, chapterIndex = 1, failedSourceId = "4read")
        assertEquals("https://sound-books.net/audio/1.mp3", match?.url)
        assertEquals("soundbooks", match?.sourceId)
        assertEquals(listOf(60L, 60L, 60L), match?.chapterDurationsSeconds)
    }

    @Test
    fun `different narration never resolves`() = runTest {
        val f = Fixture(
            books = listOf(row("sb", "sound-books.net", narrator = "Інший диктор")),
            playable = mapOf("sb" to chapters("sb", "soundbooks", 3, "sound-books.net")),
        )
        assertNull(f.resolver().resolve(book(), chapterCount = 3, chapterIndex = 1, failedSourceId = "4read"))
        assertEquals("no resolution without a proven narration", 0, f.resolutions)
    }

    @Test
    fun `blank stored narrator is unknown, never evidence`() = runTest {
        val f = Fixture(
            books = listOf(row("sb", "sound-books.net")),
            playable = mapOf("sb" to chapters("sb", "soundbooks", 3, "sound-books.net")),
        )
        assertNull(f.resolver().resolve(book(narrator = ""), chapterCount = 3, chapterIndex = 1, failedSourceId = "4read"))
        assertEquals(0, f.resolutions)
    }

    @Test
    fun `persisted count contradiction skips without a request`() = runTest {
        val f = Fixture(
            books = listOf(row("sb", "sound-books.net", totalChapters = 10)),
            playable = mapOf("sb" to chapters("sb", "soundbooks", 10, "sound-books.net")),
        )
        assertNull(f.resolver().resolve(book(), chapterCount = 3, chapterIndex = 1, failedSourceId = "4read"))
        assertEquals(0, f.resolutions)
    }

    @Test
    fun `resolved count mismatch is not a match`() = runTest {
        val f = Fixture(
            books = listOf(row("sb", "sound-books.net", totalChapters = 0)),
            playable = mapOf("sb" to chapters("sb", "soundbooks", 5, "sound-books.net")),
        )
        assertNull(f.resolver().resolve(book(), chapterCount = 3, chapterIndex = 1, failedSourceId = "4read"))
    }

    @Test
    fun `refused and failed and browser sources are skipped`() = runTest {
        val f = Fixture(
            books = listOf(
                row("r1", "sound-books.net"),
                row("r2", "audiobook-mp3.com"),
                row("r3", "4read.org"),
                row("ok", "sluhay.com.ua"),
            ),
            playable = mapOf("ok" to chapters("ok", "sluhayua", 3, "sluhay.com.ua")),
            refused = setOf("soundbooks"),
        )
        val match = f.resolver().resolve(book(), chapterCount = 3, chapterIndex = 0, failedSourceId = "audiobookmp3")
        assertEquals("sluhayua", match?.sourceId)
    }

    @Test
    fun `direct order wins and resolutions stay bounded`() = runTest {
        val f = Fixture(
            books = listOf(
                row("a", "audiobook-mp3.com"),
                row("s", "sound-books.net"),
            ),
            playable = mapOf(
                "a" to chapters("a", "audiobookmp3", 3, "audiobook-mp3.com"),
                "s" to chapters("s", "soundbooks", 3, "sound-books.net"),
            ),
        )
        val match = f.resolver().resolve(book(), chapterCount = 3, chapterIndex = 2, failedSourceId = "4read")
        assertEquals("sound first per the #465 order", "soundbooks", match?.sourceId)
        assertEquals("first verified match wins, no crawl", 1, f.resolutions)
    }

    @Test
    fun `blank mergeKey resolves nothing`() = runTest {
        val f = Fixture(books = listOf(row("sb", "sound-books.net", mergeKey = null)), playable = emptyMap())
        assertNull(f.resolver().resolve(book(mergeKey = ""), chapterCount = 3, chapterIndex = 0, failedSourceId = "4read"))
        assertEquals(0, f.resolutions)
    }

    @Test
    fun `out-of-range index resolves nothing`() = runTest {
        val f = Fixture(
            books = listOf(row("sb", "sound-books.net")),
            playable = mapOf("sb" to chapters("sb", "soundbooks", 3, "sound-books.net")),
        )
        assertNull(f.resolver().resolve(book(), chapterCount = 3, chapterIndex = 5, failedSourceId = "4read"))
        assertEquals(0, f.resolutions)
    }

    @Test
    fun `self is never a candidate`() = runTest {
        val f = Fixture(books = listOf(row("self", "sound-books.net")), playable = emptyMap())
        assertNull(f.resolver().resolve(book(), chapterCount = 3, chapterIndex = 0, failedSourceId = "4read"))
        assertTrue(f.resolutions == 0)
    }

    @Test
    fun `a mismatched sibling cannot hide the next edition on the same source`() = runTest {
        val fixture = Fixture(
            books = listOf(row("wrong", "sound-books.net", totalChapters = 10), row("right", "sound-books.net")),
            playable = mapOf("right" to chapters("right", "soundbooks", 3, "sound-books.net"))
        )
        val match = fixture.resolver(maxResolutions = 1).resolve(book(), 3, 1, "4read")
        assertEquals("soundbooks", match?.sourceId)
        assertEquals(1, fixture.resolutions)
    }
}
