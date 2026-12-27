package com.slukhayka.audiobooks.data.downloads

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.slukhayka.audiobooks.data.catalog.SourceCatalog
import com.slukhayka.audiobooks.data.db.AudiobookDatabase
import com.slukhayka.audiobooks.data.imports.LibraryImport
import com.slukhayka.audiobooks.data.source.HttpFetcher
import com.slukhayka.audiobooks.data.source.SourceAdapter
import com.slukhayka.audiobooks.data.source.SourceBook
import com.slukhayka.audiobooks.data.source.SourceBookDetail
import com.slukhayka.audiobooks.data.source.SourceChapter
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * #387 — a chapter download that dies mid-stream continues from the kept
 * partial on retry instead of starting from zero. The partial is keyed by
 * chapter AND track url (a re-resolved different url never resumes), a 206
 * resumes only on an exact slice start, and anything else restarts fresh
 * or fails with the partial kept — never silently spliced audio.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class DownloadRangeResumeTest {

    private lateinit var context: Context
    private lateinit var db: AudiobookDatabase
    private val dao get() = db.audiobookDao()
    private val audioDir: File get() = File(context.filesDir, OfflineDownloads.OFFLINE_AUDIO_DIR)

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        audioDir.deleteRecursively()
        db = Room.inMemoryDatabaseBuilder(context, AudiobookDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun tearDown() {
        audioDir.deleteRecursively()
        db.close()
    }

    private class FakeChapterAdapter(
        override val sourceId: String,
        private val book: SourceBook,
    ) : SourceAdapter {
        override val sessionBound: Boolean get() = false
        override suspend fun search(query: String): List<SourceBook> = emptyList()
        override suspend fun fetchNew(limit: Int): List<SourceBook> = emptyList()
        override suspend fun fetchCatalog(limit: Int): List<SourceBook> = listOf(book)
        override suspend fun fetchBookPage(url: String): SourceBookDetail = SourceBookDetail(
            title = book.title,
            author = book.author,
            url = url,
            chapters = listOf(SourceChapter(title = "${book.title} 1", streamUrl = book.url)),
        )
    }

    /** Scripted transport: fresh bodies die or serve whole, Range answers per mode. */
    private class ScriptedFetcher(
        var full: ByteArray,
        var freshDiesAfter: Int = -1,
        var rangeMode: RangeMode = RangeMode.SLICE,
    ) : HttpFetcher() {
        enum class RangeMode { SLICE, FULL_200, MISMATCH, NULL }

        var onRange: () -> Unit = {}
        val rangeHeaders = CopyOnWriteArrayList<Map<String, String>>()
        var sizedCalls = 0
        var freshEndsAfter: Int = -1
        var rejectFresh = false
        var rangeHeaderOverride: String? = null
        var rangeBodyLength: Int? = null
        var etag: String? = "\"v1\""

        private fun dyingStream(dieAfter: Int): InputStream {
            var delivered = 0
            return object : ByteArrayInputStream(full) {
                // Capped chunks: one bulk read must not deliver the whole
                // body at once, or the abort below never fires.
                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    if (delivered >= dieAfter) throw IOException("Software caused connection abort")
                    val n = super.read(b, off, minOf(len, 512))
                    if (n > 0) delivered += n
                    return n
                }

                override fun read(): Int {
                    if (delivered >= dieAfter) throw IOException("Software caused connection abort")
                    val n = super.read()
                    if (n >= 0) delivered++
                    return n
                }
            }
        }

        override fun getSizedStreamResult(url: String, extraHeaders: Map<String, String>): SizedStreamResult {
            sizedCalls++
            if (rejectFresh) throw IOException("Fresh recovery unavailable")
            val stream = if (freshDiesAfter in 1 until full.size) {
                dyingStream(freshDiesAfter)
            } else if (freshEndsAfter in 1 until full.size) {
                ByteArrayInputStream(full.copyOf(freshEndsAfter))
            } else {
                ByteArrayInputStream(full)
            }
            return SizedStreamResult(200, SizedStream(stream, full.size.toLong(), etag))
        }

        override fun getRangeStream(url: String, extraHeaders: Map<String, String>): RangeResponse? {
            rangeHeaders += extraHeaders
            onRange()
            return when (rangeMode) {
                RangeMode.NULL -> null
                RangeMode.FULL_200 -> RangeResponse(
                    ByteArrayInputStream(full), 200, full.size.toLong(), null, "audio/mpeg", etag
                )
                RangeMode.MISMATCH -> RangeResponse(
                    ByteArrayInputStream(full), 206, full.size.toLong(),
                    "bytes 0-${full.size - 1}/${full.size}", "audio/mpeg", etag
                )
                RangeMode.SLICE -> {
                    val start = extraHeaders["Range"]
                        ?.substringAfter("bytes=")?.substringBefore("-")?.toIntOrNull()
                        ?: return null
                    if (start <= 0 || start >= full.size) return null
                    val slice = full.copyOfRange(start, rangeBodyLength?.let { start + it } ?: full.size)
                    RangeResponse(
                        ByteArrayInputStream(slice), 206, slice.size.toLong(),
                        rangeHeaderOverride ?: "bytes $start-${full.size - 1}/${full.size}", "audio/mpeg", etag
                    )
                }
            }
        }
    }

    private fun harness(fetcher: HttpFetcher): Triple<LibraryImport, SourceCatalog, OfflineDownloads> {
        val book = SourceBook(
            title = "Книга",
            author = "Автор",
            url = "https://sluhay.com.ua/book",
            sourceId = "sluhayua",
        )
        val adapter = FakeChapterAdapter("sluhayua", book)
        val imports = LibraryImport(dao, context, listOf(adapter))
        val catalog = SourceCatalog(dao, listOf(adapter), imports)
        val downloads = OfflineDownloads(dao, context, catalog, fetcher, pauseFor = { })
        return Triple(imports, catalog, downloads)
    }

    private suspend fun importOne(imports: LibraryImport): String {
        val imported = imports.importFromSourceUrl("sluhayua", "https://sluhay.com.ua/book")
        return imported!!.id
    }

    private suspend fun chapterAndTrack(bookId: String): Pair<String, String> {
        val chapterId = dao.getChaptersListForBook(bookId).first().id
        val trackUrl = dao.getTracksForBookSync(bookId).first().url
        return chapterId to trackUrl
    }

    @Test
    fun `mid-stream abort resumes from the kept partial on retry - the issue scene`() = runBlocking {
        // Realistic scale (the issue's 80 MB chapter): the partial must
        // exceed the 64 KB copy buffers, or nothing ever reaches the disk.
        val full = ByteArray(200_000) { it.toByte() }
        val fetcher = ScriptedFetcher(full, freshDiesAfter = 100_000)
        val (imports, _, downloads) = harness(fetcher)
        val bookId = importOne(imports)
        val (chapterId, trackUrl) = chapterAndTrack(bookId)
        val resumeName = DownloadResumePolicy.resumeTempName(chapterId, trackUrl)

        val stale = File(audioDir, DownloadResumePolicy.resumeTempName(chapterId, "https://old.example/a"))
        audioDir.mkdirs()
        stale.writeText("previous URL")

        // First run dies mid-stream like the 80 MB YouTube chapter did.
        val first = downloads.downloadAudiobookOffline(bookId)
        val dirState = audioDir.listFiles()?.joinToString { it.name + ":" + it.length() }
        assertEquals("total=${first.totalChapters} sized=${fetcher.sizedCalls} dir=[$dirState]", 0, first.downloadedChapters)
        assertTrue("failure keeps old keys", stale.exists())
        val kept = File(audioDir, resumeName)
        assertTrue("the partial is kept, not deleted", kept.exists())
        val keptBytes = kept.length()
        // Whatever flushed before the abort (buffering keeps some bytes
        // in flight) — the assertion that matters is the exact reassembly
        // below; the kept prefix only decides the Range offset, read back
        // dynamically.
        assertTrue("partial holds real bytes, got $keptBytes", keptBytes in 1 until full.size)

        // Second run resumes: one Range request, append, verified complete.
        val second = downloads.downloadAudiobookOffline(bookId)
        assertEquals(1, second.downloadedChapters)
        assertTrue(fetcher.rangeHeaders.any { it["Range"] == "bytes=$keptBytes-" && it["If-Range"] == "\"v1\"" })
        val target = File(audioDir, "$chapterId.mp3")
        assertTrue(target.exists())
        assertArrayEquals("prefix from run one + slice from run two", full, target.readBytes())
        assertTrue("no resume temp left behind", audioDir.listFiles()?.none { it.name.endsWith(".mp3.resume") } ?: true)
    }

    @Test
    fun `premature EOF preserves interrupted chapter for range retry`() = runBlocking {
        val full = ByteArray(200_000) { it.toByte() }
        val fetcher = ScriptedFetcher(full).apply { freshEndsAfter = 100_000 }
        val (imports, _, downloads) = harness(fetcher)
        val bookId = importOne(imports)
        val (chapterId, trackUrl) = chapterAndTrack(bookId)
        val first = downloads.downloadAudiobookOffline(bookId)
        assertEquals(0, first.downloadedChapters)
        val kept = File(audioDir, DownloadResumePolicy.resumeTempName(chapterId, trackUrl))
        assertArrayEquals(full.copyOf(100_000), kept.readBytes())
        assertTrue(!File(audioDir, "$chapterId.mp3").exists())

        val recovered = downloads.downloadAudiobookOffline(bookId)
        assertEquals(1, recovered.downloadedChapters)
        assertTrue(fetcher.rangeHeaders.any { it["Range"] == "bytes=100000-" })
        assertArrayEquals(full, File(audioDir, "$chapterId.mp3").readBytes())
        assertEquals("retry uses retained bytes instead of a fresh download", 1, fetcher.sizedCalls)
        assertTrue(!kept.exists())
    }

    @Test
    fun `server ignoring range restarts fresh`() = runBlocking {
        val full = ByteArray(2048) { it.toByte() }
        val fetcher = ScriptedFetcher(full, rangeMode = ScriptedFetcher.RangeMode.FULL_200)
        val (imports, _, downloads) = harness(fetcher)
        val bookId = importOne(imports)
        val (chapterId, trackUrl) = chapterAndTrack(bookId)
        File(audioDir, DownloadResumePolicy.resumeTempName(chapterId, trackUrl))
            .also { audioDir.mkdirs() }
            .writeBytes(full.copyOfRange(0, 512))
        File(audioDir, DownloadResumePolicy.resumeTempName(chapterId, trackUrl) + ".etag").writeText("\"v1\"")

        val result = downloads.downloadAudiobookOffline(bookId)
        assertEquals(1, result.downloadedChapters)
        assertArrayEquals(full, File(audioDir, "$chapterId.mp3").readBytes())
    }

    @Test
    fun `a reused partial path survives both completion and a late failed stash`() = runBlocking {
        val full = ByteArray(2048) { it.toByte() }
        val fetcher = ScriptedFetcher(full)
        val (imports, _, downloads) = harness(fetcher)
        val bookId = importOne(imports)
        val (chapterId, url) = chapterAndTrack(bookId)
        audioDir.mkdirs()
        val path = File(audioDir, DownloadResumePolicy.resumeTempName(chapterId, url))
        val replacement = ByteArray(512) { 42 }
        for (mode in listOf(ScriptedFetcher.RangeMode.NULL, ScriptedFetcher.RangeMode.SLICE)) {
            fetcher.rangeMode = mode
            path.writeBytes(full.copyOf(512))
            val validator = File(path.path + ".etag")
            validator.writeText("\"v1\"")
            val modified = path.lastModified()
            fetcher.onRange = {
                check(!path.exists())
                path.writeBytes(replacement)
                validator.writeText("\"replacement\"")
                check(path.setLastModified(modified))
            }
            val result = downloads.downloadAudiobookOffline(bookId)
            assertEquals(if (mode == ScriptedFetcher.RangeMode.NULL) 0 else 1, result.downloadedChapters)
            assertArrayEquals(replacement, path.readBytes())
            assertEquals("\"replacement\"", validator.readText())
        }
        assertEquals(2, fetcher.rangeHeaders.size)
        assertArrayEquals(full, File(audioDir, "$chapterId.mp3").readBytes())
    }

    @Test
    fun `transport failure keeps the partial and spends no fresh request`() = runBlocking {
        val full = ByteArray(2048) { it.toByte() }
        val fetcher = ScriptedFetcher(full, rangeMode = ScriptedFetcher.RangeMode.NULL)
        val (imports, _, downloads) = harness(fetcher)
        val bookId = importOne(imports)
        val (chapterId, trackUrl) = chapterAndTrack(bookId)
        val resumeFile = File(audioDir, DownloadResumePolicy.resumeTempName(chapterId, trackUrl))
            .also { audioDir.mkdirs() }
        resumeFile.writeBytes(full.copyOfRange(0, 512))
        File(resumeFile.path + ".etag").writeText("\"v1\"")

        val result = downloads.downloadAudiobookOffline(bookId)
        assertEquals(0, result.downloadedChapters)
        assertEquals("partial kept for the next run", 512, resumeFile.length())
        assertEquals("no wasted fresh request on a dead transport", 0, fetcher.sizedCalls)
    }

    @Test
    fun `mismatched slice restarts fresh`() = runBlocking {
        val full = ByteArray(2048) { it.toByte() }
        val fetcher = ScriptedFetcher(full, rangeMode = ScriptedFetcher.RangeMode.MISMATCH)
        val (imports, _, downloads) = harness(fetcher)
        val bookId = importOne(imports)
        val (chapterId, trackUrl) = chapterAndTrack(bookId)
        File(audioDir, DownloadResumePolicy.resumeTempName(chapterId, trackUrl))
            .also { audioDir.mkdirs() }
            .writeBytes(full.copyOfRange(0, 512))
        File(audioDir, DownloadResumePolicy.resumeTempName(chapterId, trackUrl) + ".etag").writeText("\"v1\"")

        val result = downloads.downloadAudiobookOffline(bookId)
        assertEquals(1, result.downloadedChapters)
        assertArrayEquals(full, File(audioDir, "$chapterId.mp3").readBytes())
    }

    @Test
    fun `re-resolved different url never resumes the old partial`() = runBlocking {
        val full = ByteArray(2048) { it.toByte() }
        val fetcher = ScriptedFetcher(full)
        val (imports, _, downloads) = harness(fetcher)
        val bookId = importOne(imports)
        val (chapterId, _) = chapterAndTrack(bookId)
        // A stale partial from a previous (different) track url.
        val stale = File(audioDir, DownloadResumePolicy.resumeTempName(chapterId, "https://old.example/a.mp3"))
            .also { audioDir.mkdirs() }
        stale.writeBytes(ByteArray(512) { 0x7F })
        val older = File(audioDir, DownloadResumePolicy.resumeTempName(chapterId, "https://older.example/a"))
        older.writeText("older")
        val tag = File(older.path + ".etag").apply { writeText("\"v1\"") }
        val orphan = File(audioDir, DownloadResumePolicy.resumeTempName(chapterId, "orphan") + ".etag")
        orphan.writeText("\"v2\"")
        val sibling = File(audioDir, DownloadResumePolicy.resumeTempName("$chapterId.extra", "https://other.example/a"))
        sibling.writeText("other chapter")

        val result = downloads.downloadAudiobookOffline(bookId)
        assertEquals(1, result.downloadedChapters)
        assertTrue("no Range without an adopted partial", fetcher.rangeHeaders.isEmpty())
        assertArrayEquals(full, File(audioDir, "$chapterId.mp3").readBytes())
        assertTrue("stale key cleaned on completion", !stale.exists())
        assertTrue("all stale keys cleaned", !older.exists())
        assertEquals("other chapter", sibling.readText())
        assertTrue("old and orphan validators removed", !tag.exists() && !orphan.exists())
    }
    @Test
    fun `changed audio at same URL with equal total restarts instead of splicing`() = runBlocking {
        val firstAudio = ByteArray(200_000) { 1 }
        val replacement = ByteArray(200_000) { 2 }
        val fetcher = ScriptedFetcher(firstAudio, freshDiesAfter = 100_000)
        val (imports, _, downloads) = harness(fetcher)
        val bookId = importOne(imports)
        val (chapterId, trackUrl) = chapterAndTrack(bookId)
        assertEquals(0, downloads.downloadAudiobookOffline(bookId).downloadedChapters)
        val partial = File(audioDir, DownloadResumePolicy.resumeTempName(chapterId, trackUrl))
        assertTrue("a real prefix must reach disk before the abort", partial.length() in 1 until firstAudio.size)
        assertArrayEquals(firstAudio.copyOf(partial.length().toInt()), partial.readBytes())
        assertEquals("\"v1\"", File(partial.path + ".etag").readText())
        fetcher.full = replacement
        fetcher.etag = "\"v2\""
        fetcher.freshDiesAfter = -1
        // The fake deliberately returns 206 despite mismatching If-Range.
        val restarted = harness(fetcher).third
        assertEquals(1, restarted.downloadAudiobookOffline(bookId).downloadedChapters)
        assertArrayEquals(replacement, File(audioDir, "$chapterId.mp3").readBytes())
        assertEquals(2, fetcher.sizedCalls)
        assertTrue(!File(partial.path + ".etag").exists())
    }

    @Test
    fun `unvalidated legacy partial is discarded without range request`() = runBlocking {
        val replacement = ByteArray(4096) { 2 }
        val fetcher = ScriptedFetcher(replacement).apply { etag = null }
        val (imports, _, downloads) = harness(fetcher)
        val bookId = importOne(imports)
        val (chapterId, trackUrl) = chapterAndTrack(bookId)
        val partial = File(audioDir, DownloadResumePolicy.resumeTempName(chapterId, trackUrl))
        audioDir.mkdirs()
        partial.writeBytes(ByteArray(1024) { 1 })
        assertEquals(1, downloads.downloadAudiobookOffline(bookId).downloadedChapters)
        assertTrue(fetcher.rangeHeaders.isEmpty())
        assertArrayEquals(replacement, File(audioDir, "$chapterId.mp3").readBytes())
        assertTrue(!partial.exists())
    }

    @Test
    fun `resume accepts 8192 byte validators and discards oversized legacy pairs`() = runBlocking {
        val tag = "\"" + "a".repeat(8190) + "\""
        val fetcher = ScriptedFetcher(ByteArray(200_000) { 1 }, freshDiesAfter = 100_000).apply { etag = tag }
        val (imports, _, downloads) = harness(fetcher)
        val bookId = importOne(imports)
        val (chapterId, trackUrl) = chapterAndTrack(bookId)
        val partial = File(audioDir, DownloadResumePolicy.resumeTempName(chapterId, trackUrl))
        val validator = File(partial.path + ".etag")
        assertEquals(0, downloads.downloadAudiobookOffline(bookId).downloadedChapters)
        assertEquals(tag, validator.readText())
        validator.writeText("\"" + "a".repeat(8191) + "\"")
        fetcher.freshDiesAfter = -1
        assertEquals(1, downloads.downloadAudiobookOffline(bookId).downloadedChapters)
        assertTrue(fetcher.rangeHeaders.isEmpty())
        assertTrue(!partial.exists() && !validator.exists())
    }

    @Test
    fun `interrupted body without strong validator is never retained for append`() = runBlocking {
        for (validator in listOf(null, "W/\"v1\"", "\"" + "a".repeat(8191) + "\"")) {
            val fetcher = ScriptedFetcher(ByteArray(200_000) { 1 }, freshDiesAfter = 100_000).apply { etag = validator }
            val (imports, _, downloads) = harness(fetcher)
            val bookId = importOne(imports)
            val (chapterId, trackUrl) = chapterAndTrack(bookId)
            assertEquals(0, downloads.downloadAudiobookOffline(bookId).downloadedChapters)
            val partial = File(audioDir, DownloadResumePolicy.resumeTempName(chapterId, trackUrl))
            assertTrue(!partial.exists())
            assertTrue(!File(partial.path + ".etag").exists())
        }
    }

    @Test
    fun `206 omitting validator cannot append replacement bytes`() = runBlocking {
        val replacement = ByteArray(4096) { 2 }
        val fetcher = ScriptedFetcher(replacement).apply { etag = null }
        val (imports, _, downloads) = harness(fetcher)
        val bookId = importOne(imports)
        val (chapterId, trackUrl) = chapterAndTrack(bookId)
        val partial = File(audioDir, DownloadResumePolicy.resumeTempName(chapterId, trackUrl))
        audioDir.mkdirs()
        partial.writeBytes(ByteArray(1024) { 1 })
        File(partial.path + ".etag").writeText("\"v1\"")
        assertEquals(1, downloads.downloadAudiobookOffline(bookId).downloadedChapters)
        assertEquals(1, fetcher.rangeHeaders.size)
        assertEquals(1, fetcher.sizedCalls)
        assertArrayEquals(replacement, File(audioDir, "$chapterId.mp3").readBytes())
        assertTrue(!File(partial.path + ".etag").exists())
    }

    @Test
    fun `unknown total resumed slice stays partial until known total proves completion`() = runBlocking {
        val full = ByteArray(200_000) { (it % 251).toByte() }
        val fetcher = ScriptedFetcher(full).apply {
            rangeHeaderOverride = "bytes 100000-100099/*"
            rangeBodyLength = 100
        }
        val (imports, _, downloads) = harness(fetcher)
        val bookId = importOne(imports)
        val (chapterId, trackUrl) = chapterAndTrack(bookId)
        audioDir.mkdirs()
        val partial = File(audioDir, DownloadResumePolicy.resumeTempName(chapterId, trackUrl))
        partial.writeBytes(full.copyOfRange(0, 100_000))
        File(partial.path + ".etag").writeText("\"v1\"")
        assertEquals(0, downloads.downloadAudiobookOffline(bookId).downloadedChapters)
        assertTrue(!File(audioDir, "$chapterId.mp3").exists())
        assertTrue(dao.getTracksForBookSync(bookId).first().localFilePath.isNullOrBlank())
        assertArrayEquals(full.copyOfRange(0, 100_100), partial.readBytes())
        assertEquals(1, fetcher.rangeHeaders.size)
        assertEquals(0, fetcher.sizedCalls)
        fetcher.rangeHeaderOverride = null
        fetcher.rangeBodyLength = null
        assertEquals(1, downloads.downloadAudiobookOffline(bookId).downloadedChapters)
        assertEquals("bytes=100100-", fetcher.rangeHeaders.last()["Range"])
        assertArrayEquals(full, File(audioDir, "$chapterId.mp3").readBytes())
        assertEquals(0, fetcher.sizedCalls)
    }

    @Test
    fun `known total with complete short range body cannot publish incomplete audio`() = runBlocking {
        val full = ByteArray(200_000) { (it % 251).toByte() }
        val fetcher = ScriptedFetcher(full).apply {
            rangeHeaderOverride = "bytes 100000-100099/200000"
            rangeBodyLength = 100
        }
        val (imports, _, downloads) = harness(fetcher)
        val bookId = importOne(imports)
        val (chapterId, trackUrl) = chapterAndTrack(bookId)
        audioDir.mkdirs()
        val partial = File(audioDir, DownloadResumePolicy.resumeTempName(chapterId, trackUrl))
        partial.writeBytes(full.copyOfRange(0, 100_000))
        File(partial.path + ".etag").writeText("\"v1\"")
        assertEquals(0, downloads.downloadAudiobookOffline(bookId).downloadedChapters)
        assertTrue(!File(audioDir, "$chapterId.mp3").exists())
        assertTrue(dao.getTracksForBookSync(bookId).first().localFilePath.isNullOrBlank())
        assertEquals(1, fetcher.rangeHeaders.size)
        assertEquals(0, fetcher.sizedCalls)
    }

    @Test
    fun `numeric total overflow cannot become an unknown total`() = runBlocking {
        rejectSlice("bytes 100000-100099/999999999999999999999999", expectKept = false)
    }

    @Test
    fun `oversized body matching total cannot contradict the slice end`() = runBlocking {
        rejectSlice("bytes 100000-100098/100100", expectKept = true)
    }

    private suspend fun rejectSlice(header: String, expectKept: Boolean) {
        val full = ByteArray(100_100) { (it % 251).toByte() }
        val fetcher = ScriptedFetcher(full).apply {
            rangeHeaderOverride = header
            rangeBodyLength = 100
            rejectFresh = true
        }
        val (imports, _, downloads) = harness(fetcher)
        val bookId = importOne(imports)
        val (chapterId, trackUrl) = chapterAndTrack(bookId)
        audioDir.mkdirs()
        val partial = File(audioDir, DownloadResumePolicy.resumeTempName(chapterId, trackUrl))
        partial.writeBytes(full.copyOfRange(0, 100_000))
        File(partial.path + ".etag").writeText("\"v1\"")
        assertEquals(header, 0, downloads.downloadAudiobookOffline(bookId).downloadedChapters)
        assertTrue(header, !File(audioDir, "$chapterId.mp3").exists())
        assertTrue(header, dao.getTracksForBookSync(bookId).first().localFilePath.isNullOrBlank())
        assertEquals(header, 1, fetcher.rangeHeaders.size)
        if (expectKept) assertArrayEquals(full.copyOfRange(0, 100_000), partial.readBytes())
        assertEquals(if (expectKept) 0 else 1, fetcher.sizedCalls)
    }
}
