package com.slukhayka.audiobooks.data.downloads

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.slukhayka.audiobooks.data.catalog.SourceCatalog
import com.slukhayka.audiobooks.data.db.AudiobookDao
import com.slukhayka.audiobooks.data.db.AudiobookDatabase
import com.slukhayka.audiobooks.data.db.AudiobookEntity
import com.slukhayka.audiobooks.data.db.ChapterEntity
import com.slukhayka.audiobooks.data.db.EditionEntity
import com.slukhayka.audiobooks.data.db.SourceEntity
import com.slukhayka.audiobooks.data.db.SourceTrackEntity
import com.slukhayka.audiobooks.data.imports.LibraryImport
import com.slukhayka.audiobooks.data.privacy.PacingParams
import com.slukhayka.audiobooks.data.privacy.PacingPolicy
import com.slukhayka.audiobooks.data.source.DownloadPermissionRecord
import com.slukhayka.audiobooks.data.source.DownloadPermissionVerdict
import com.slukhayka.audiobooks.data.source.SourceDownloadPermissionStore
import com.slukhayka.audiobooks.data.source.HttpFetcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.async
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * ADR-0037 (spec-49 T1) — a book whose ONLY audio sources are refused
 * refuses the offline download UP FRONT: before any pacing, fetch or file
 * write. A book with real local files (or an allowed source) is unaffected,
 * and the honest zero-chapter refusal keeps the pre-ADR-0037 result shape.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = android.app.Application::class)
class RefusedSourceDownloadTest {

    private lateinit var context: Context
    private lateinit var db: AudiobookDatabase
    private lateinit var dao: AudiobookDao
    private lateinit var refusal: MutableStateFlow<Set<String>>

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        File(context.filesDir, OfflineDownloads.OFFLINE_AUDIO_DIR).deleteRecursively()
        db = Room.inMemoryDatabaseBuilder(context, AudiobookDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        dao = db.audiobookDao()
        refusal = MutableStateFlow(emptySet())
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun harness(): OfflineDownloads {
        val imports = LibraryImport(dao, context, emptyList())
        val catalog = SourceCatalog(dao, emptyList(), imports, sourceAudioRefusal = refusal)
        return OfflineDownloads(
            dao, context, catalog,
            fetcher = HttpFetcher(),
            pacing = PacingPolicy(PacingParams(minPauseMillis = 0, maxPauseMillis = 0)),
            pauseFor = { },
            sourceAudioRefusal = refusal
        )
    }

    private fun seedBook(bookId: String, sourceType: String = "soundbooks") = runBlocking {
        dao.insertAudiobooks(
            listOf(
                AudiobookEntity(
                    id = bookId,
                    title = "Книга $bookId",
                    author = "Автор",
                    narrator = "",
                    description = "",
                    coverDrawableRes = 0,
                    sourceUrl = "https://sound-books.net/book/$bookId",
                    genre = ""
                )
            )
        )
        val editionId = "ed-$bookId"
        dao.insertEdition(
            EditionEntity(id = editionId, workId = bookId, narrator = "", totalChapters = 2)
        )
        dao.insertChapters(
            (0 until 2).map { index ->
                ChapterEntity(
                    id = "$bookId-ch$index",
                    bookId = bookId,
                    chapterIndex = index,
                    title = "Розділ ${index + 1}",
                    durationSeconds = 60L,
                    editionId = editionId
                )
            }
        )
        dao.insertSources(
            listOf(
                SourceEntity(
                    id = "soundbooks-$bookId",
                    bookId = bookId,
                    editionId = editionId,
                    type = sourceType,
                    url = "https://sound-books.net/book/$bookId"
                )
            )
        )
        dao.insertTracks(
            (0 until 2).map { index ->
                SourceTrackEntity(
                    id = "soundbooks-$bookId-tr$index",
                    sourceId = "soundbooks-$bookId",
                    trackIndex = index,
                    url = "https://arch.sound-books.net/audio/$bookId/$index.mp3"
                )
            }
        )
    }

    @Test
    fun `confirmed wrong work during an open HTTP request never becomes ready offline audio`() =
        assertMismatchDuringHttp(canonical = false, legacy = false, healthy = false)

    @Test
    fun `canonical primary source confirmation blocks a suspended download`() =
        assertMismatchDuringHttp(canonical = true, legacy = false, healthy = false)

    @Test
    fun `legacy chapter without Edition keeps selected source ownership during suspended HTTP`() =
        assertMismatchDuringHttp(canonical = false, legacy = true, healthy = false)

    @Test
    fun `same site healthy physical copy is not blocked by another source verdict`() =
        assertMismatchDuringHttp(canonical = false, legacy = false, healthy = true)

    @Test
    fun `a mismatch confirmed during URL lookup refuses reuse`() = assertMismatchDuringReuse(byHash = false)

    @Test
    fun `a mismatch confirmed during hash lookup removes the new file and keeps the original`() =
        assertMismatchDuringReuse(byHash = true)

    private fun assertMismatchDuringReuse(byHash: Boolean) = runBlocking {
        val bookId = "assessment-reuse-$byHash"
        seedBook(bookId)
        val sourceId = "soundbooks-$bookId"
        val confirmed = java.util.concurrent.atomic.AtomicBoolean(false)
        val shared = File.createTempFile("shared", ".mp3", context.cacheDir).apply {
            writeBytes(ByteArray(4096))
        }
        val audioRoot = File(context.cacheDir, "$bookId-audio")
        try {
            val guardedDao = object : AudiobookDao by dao {
                private fun sharedTrack(url: String): SourceTrackEntity {
                    confirmed.set(true)
                    return SourceTrackEntity("shared-track", "shared-source", 0, url,
                        localFilePath = shared.absolutePath, contentHash = "fixture", isDownloaded = true)
                }

                override suspend fun getDownloadedTrackByUrl(url: String): SourceTrackEntity? =
                    if (byHash) null else sharedTrack(url)

                override suspend fun getTrackByContentHash(hash: String): SourceTrackEntity? {
                    if (!byHash) return null
                    assertEquals("unverified audio must still have a private temp path", 0,
                        audioRoot.walkTopDown().count { it.isFile && it.extension == "mp3" })
                    return sharedTrack("https://example.com/audio")
                }
            }
            val lookup = com.slukhayka.audiobooks.data.metadata.SourceContentAssessmentLookup { source, edition ->
                if (confirmed.get() && source == sourceId && edition == "ed-$bookId")
                    com.slukhayka.audiobooks.data.metadata.SourceContentAssessment(
                        source, edition,
                        com.slukhayka.audiobooks.data.metadata.SourceContentFinding.WRONG_WORK,
                        com.slukhayka.audiobooks.data.metadata.SourceContentConfidence.CONFIRMED,
                        1000L, "synthetic controlled mismatch")
                else null
            }
            val catalog = SourceCatalog(guardedDao, emptyList(), LibraryImport(guardedDao, context, emptyList()),
                contentAssessments = lookup)
            val fetcher = object : HttpFetcher() {
                override fun headContentLength(url: String, extraHeaders: Map<String, String>): Long? = 4096L
                override fun getSizedStreamResult(url: String, extraHeaders: Map<String, String>): SizedStreamResult {
                    check(byHash) { "URL reuse must not open the network stream" }
                    return SizedStreamResult(200, SizedStream(ByteArray(4096).inputStream(), 4096L))
                }
            }
            val result = OfflineDownloads(guardedDao, context, catalog, fetcher = fetcher, filesDirOverride = audioRoot,
                pacing = PacingPolicy(PacingParams(minPauseMillis = 0, maxPauseMillis = 0)), pauseFor = {})
                .downloadAudiobookOffline(bookId)
            assertEquals(0, result.reusedChapters)
            assertEquals(0, result.downloadedChapters)
            assertEquals(0, tracksOnDisk(bookId))
            dao.getTracksForSourceSync(sourceId).forEach { assertNull(it.contentHash) }
            org.junit.Assert.assertTrue(confirmed.get())
            org.junit.Assert.assertTrue(shared.isFile)
            assertEquals(0, audioRoot.walkTopDown().count { it.isFile && it.extension == "mp3" })
        } finally {
            audioRoot.deleteRecursively()
            shared.delete()
        }
    }

    private fun assertMismatchDuringHttp(canonical: Boolean, legacy: Boolean, healthy: Boolean) = runBlocking {
        val bookId = "assessment-mid-flight-$canonical-$legacy-$healthy"
        seedBook(bookId)
        val editionId = "ed-$bookId"
        val originalId = "soundbooks-$bookId"
        val physicalSourceId = if (canonical) "soundbooks-$editionId" else originalId
        if (canonical) {
            val source = dao.getSourcesForBookSync(bookId).single()
            dao.insertSources(listOf(source.copy(id = physicalSourceId)))
            dao.insertTracks(dao.getTracksForSourceSync(originalId).map { it.copy(sourceId = physicalSourceId) })
            dao.deleteSourceById(originalId)
        }
        if (legacy) dao.insertChapters(dao.getChaptersListForBook(bookId).map { it.copy(editionId = null) })
        val rejectedKey = if (canonical || healthy) "soundbooks" else physicalSourceId
        val confirmed = java.util.concurrent.atomic.AtomicBoolean(false)
        val entered = CompletableDeferred<Unit>()
        val release = java.util.concurrent.CountDownLatch(1)
        val calls = java.util.concurrent.atomic.AtomicInteger()
        val root = File(context.cacheDir, "assessment-mid-flight-audio")
        root.deleteRecursively()
        val lookup = com.slukhayka.audiobooks.data.metadata.SourceContentAssessmentLookup { source, edition ->
            if (confirmed.get() && source == rejectedKey && edition == editionId)
                com.slukhayka.audiobooks.data.metadata.SourceContentAssessment(
                    source, edition,
                    com.slukhayka.audiobooks.data.metadata.SourceContentFinding.WRONG_WORK,
                    com.slukhayka.audiobooks.data.metadata.SourceContentConfidence.CONFIRMED,
                    1000L, "synthetic controlled mismatch")
            else null
        }
        val fetcher = object : HttpFetcher() {
            override fun headContentLength(url: String, extraHeaders: Map<String, String>): Long? = 128000L
            override fun getSizedStreamResult(url: String, extraHeaders: Map<String, String>): SizedStreamResult {
                calls.incrementAndGet()
                entered.complete(Unit)
                check(release.await(10, java.util.concurrent.TimeUnit.SECONDS)) { "controlled HTTP latch not released" }
                // Different chapters must not enter the unrelated hash-sharing path.
                val bytes = ByteArray(128000) { url[it % url.length].code.toByte() }
                return SizedStreamResult(200, SizedStream(bytes.inputStream(), 128000L))
            }
            override fun getRangeStream(url: String, extraHeaders: Map<String, String>): RangeResponse? =
                error("a fresh synthetic download must not send Range")
        }
        val catalog = SourceCatalog(dao, emptyList(), LibraryImport(dao, context, emptyList()),
            contentAssessments = lookup)
        val downloads = OfflineDownloads(dao, context, catalog, fetcher = fetcher,
            filesDirOverride = root,
            pacing = PacingPolicy(PacingParams(minPauseMillis = 0, maxPauseMillis = 0)), pauseFor = {})
        try {
            val download = async { downloads.downloadAudiobookOffline(bookId) }
            try {
                withTimeout(10_000L) { entered.await() }
                assertFalse("selection happened before the content verdict", confirmed.get())
                confirmed.set(true)
            } finally {
                release.countDown()
            }
            val result = withTimeout(20_000L) { download.await() }
            if (healthy) {
                assertEquals("verdict for primary copy must not reject another physical copy", 2, result.downloadedChapters)
                org.junit.Assert.assertTrue(dao.getAudiobookById(bookId)!!.isDownloaded)
                dao.getTracksForSourceSync(physicalSourceId).forEach {
                    org.junit.Assert.assertTrue(it.isDownloaded)
                    org.junit.Assert.assertTrue(it.localFilePath?.let(::File)?.isFile == true)
                }
                return@runBlocking
            }
            assertEquals("in-flight mismatch must not be promoted to ready audio", 0, result.downloadedChapters)
            assertFalse(dao.getAudiobookById(bookId)!!.isDownloaded)
            val tracks = dao.getTracksForSourceSync(physicalSourceId)
            tracks.forEach {
                assertNull("confirmed wrong-work bytes must not become a persisted local locator", it.localFilePath)
                assertFalse(it.isDownloaded)
            }
            assertEquals("a confirmed mismatch leaves no final audio", 0,
                root.walkTopDown().filter { it.isFile && it.extension == "mp3" }.count())
            org.junit.Assert.assertTrue("the test exercised an actual fake HTTP request", calls.get() > 0)
        } finally {
            release.countDown()
            root.deleteRecursively()
        }
    }

    @Test
    fun `a refused-only book refuses the download before any fetch`() = runBlocking {
        seedBook("refuseddl")
        refusal.value = setOf("soundbooks")

        val outcome = harness().downloadAudiobookOffline("refuseddl")

        assertEquals(0, outcome.totalChapters)
        assertEquals(0, outcome.downloadedChapters)
        assertEquals(false, dao.getAudiobookById("refuseddl")!!.isDownloaded)
        assertEquals(0f, dao.getAudiobookById("refuseddl")!!.downloadProgress)
        // Nothing was written to disk.
        assertEquals(0, tracksOnDisk("refuseddl"))
    }

    @Test
    fun `undoing the refusal lets the download run again`() = runBlocking {
        seedBook("refuseddl2")
        refusal.value = setOf("soundbooks")
        assertEquals(0, harness().downloadAudiobookOffline("refuseddl2").totalChapters)

        refusal.value = emptySet()

        val outcome = harness().downloadAudiobookOffline("refuseddl2")
        // The pairing sees the refused-exempt pool again; the loop runs
        // (non-reachable urls → every chapter fails honestly — no network).
        assertEquals(2, outcome.totalChapters)
    }

    @Test
    fun `no refusal keeps the download loop unchanged`() = runBlocking {
        seedBook("plaindl")

        val outcome = harness().downloadAudiobookOffline("plaindl")

        assertEquals(2, outcome.totalChapters)
        assertEquals(0, outcome.downloadedChapters)
    }

    @Test
    fun `denied live permission leaves no requests files or download metadata`() = runBlocking {
        assertPermissionRefusesWithoutSideEffects(DownloadPermissionVerdict.DENIED, 0L)
    }

    @Test
    fun `expired live allow leaves no requests files or download metadata`() = runBlocking {
        assertPermissionRefusesWithoutSideEffects(
            DownloadPermissionVerdict.ALLOWED,
            SourceDownloadPermissionStore.TTL_MS,
        )
    }

    private suspend fun assertPermissionRefusesWithoutSideEffects(
        verdict: DownloadPermissionVerdict,
        ageMillis: Long,
    ) {
        val bookId = "permission-${verdict.name}-$ageMillis"
        seedBook(bookId, sourceType = "audiobookmp3")
        val beforeBook = dao.getAudiobookById(bookId)
        val beforeTracks = dao.getTracksForBookSync(bookId)
        val beforeSources = dao.getSourcesForBookSync(bookId)
        val requestUrls = java.util.concurrent.CopyOnWriteArrayList<String>()
        val fetcher = object : HttpFetcher() {
            override fun headContentLength(url: String, extraHeaders: Map<String, String>): Long? {
                requestUrls.add(url)
                return 16L
            }

            override fun getSizedStreamResult(
                url: String,
                extraHeaders: Map<String, String>,
            ): SizedStreamResult {
                requestUrls.add(url)
                return SizedStreamResult(200, SizedStream(ByteArray(16).inputStream(), 16L))
            }
        }
        val permissionFile = File.createTempFile("download-permission", ".tsv", context.cacheDir)
        val root = File(context.cacheDir, "permission-audio-$bookId")
        root.deleteRecursively()
        try {
            val permissions = SourceDownloadPermissionStore(permissionFile)
            val observedAt = 1_000_000L
            permissions.record(DownloadPermissionRecord(verdict, observedAt), "audiobookmp3")
            val imports = LibraryImport(dao, context, emptyList())
            val catalog = SourceCatalog(dao, emptyList(), imports)
            val downloads = OfflineDownloads(
                dao, context, catalog,
                fetcher = fetcher,
                nowMillis = { observedAt + ageMillis },
                filesDirOverride = root,
                downloadPermissions = permissions,
                pacing = PacingPolicy(PacingParams(minPauseMillis = 0, maxPauseMillis = 0)),
                pauseFor = { },
            )

            val estimate = downloads.estimateOfflineSize(bookId)
            assertNull("a forbidden source has no size probe", estimate.totalBytes)
            assertEquals(0, estimate.knownCount)
            val outcome = downloads.downloadAudiobookOffline(bookId)

            assertEquals(0, outcome.totalChapters)
            assertEquals(0, outcome.downloadedChapters)
            assertEquals("no HEAD or audio request", emptyList<String>(), requestUrls.toList())
            assertFalse("no download directory, temporary file or final audio", root.exists())
            assertEquals("aggregate download metadata is untouched", beforeBook, dao.getAudiobookById(bookId))
            assertEquals("track paths and downloaded flags are untouched", beforeTracks, dao.getTracksForBookSync(bookId))
            assertEquals("no downloaded Source is created", beforeSources, dao.getSourcesForBookSync(bookId))
        } finally {
            permissionFile.delete()
            root.deleteRecursively()
        }
    }

    @Test
    fun `preview uses the physical source and rechecks permission before every HEAD`() = runBlocking {
        val bookId = "preview-expiry"
        // The card URL is Sound-Books; its actual selected Source needs live permission.
        seedBook(bookId, sourceType = "audiobookmp3")
        val permissionFile = File.createTempFile("preview-permission", ".tsv", context.cacheDir)
        try {
            val permissions = SourceDownloadPermissionStore(permissionFile)
            val observedAt = 1_000_000L
            var now = observedAt
            permissions.record(DownloadPermissionRecord(DownloadPermissionVerdict.ALLOWED, observedAt), "audiobookmp3")
            val requests = java.util.concurrent.CopyOnWriteArrayList<String>()
            val fetcher = object : HttpFetcher() {
                override fun headContentLength(url: String, extraHeaders: Map<String, String>): Long? {
                    requests += url
                    now = observedAt + SourceDownloadPermissionStore.TTL_MS
                    return 256L
                }
            }
            val downloads = OfflineDownloads(
                dao, context, SourceCatalog(dao, emptyList(), LibraryImport(dao, context, emptyList())),
                fetcher = fetcher, nowMillis = { now }, downloadPermissions = permissions,
            )

            val estimate = downloads.estimateOfflineSize(bookId)

            assertEquals("fresh allowed source is still probed", 1, requests.size)
            assertEquals(256L, estimate.totalBytes)
            assertEquals(1, estimate.knownCount)
            assertEquals(2, estimate.totalCount)
            assertEquals(true, estimate.isApproximate)
            assertEquals(0, tracksOnDisk(bookId))
        } finally {
            permissionFile.delete()
        }
    }

    @Test
    fun `permission expiring during pacing opens no audio or range request`() = runBlocking {
        val bookId = "pacing-expiry"
        seedBook(bookId, sourceType = "audiobookmp3")
        val permissionFile = File.createTempFile("pacing-permission", ".tsv", context.cacheDir)
        val root = File(context.cacheDir, "pacing-expiry-audio")
        root.deleteRecursively()
        try {
            val permissions = SourceDownloadPermissionStore(permissionFile)
            val observedAt = 1_000_000L
            val now = java.util.concurrent.atomic.AtomicLong(observedAt)
            permissions.record(DownloadPermissionRecord(DownloadPermissionVerdict.ALLOWED, observedAt), "audiobookmp3")
            val requests = java.util.concurrent.atomic.AtomicInteger()
            val fetcher = object : HttpFetcher() {
                override fun getSizedStreamResult(url: String, extraHeaders: Map<String, String>): SizedStreamResult {
                    requests.incrementAndGet()
                    return SizedStreamResult(200, SizedStream(ByteArray(256).inputStream(), 256L))
                }
                override fun getRangeStream(url: String, extraHeaders: Map<String, String>): RangeResponse? {
                    requests.incrementAndGet()
                    return null
                }
            }
            val beforeTracks = dao.getTracksForBookSync(bookId)
            val downloads = OfflineDownloads(
                dao, context, SourceCatalog(dao, emptyList(), LibraryImport(dao, context, emptyList())),
                fetcher = fetcher, filesDirOverride = root,
                nowMillis = { now.get() }, downloadPermissions = permissions,
                pacing = PacingPolicy(PacingParams(minPauseMillis = 0, maxPauseMillis = 0)),
                pauseFor = { now.set(observedAt + SourceDownloadPermissionStore.TTL_MS) },
            )

            val result = downloads.downloadAudiobookOffline(bookId)

            assertEquals(2, result.totalChapters)
            assertEquals(0, result.downloadedChapters)
            assertEquals("permission is checked after the pacing suspension", 0, requests.get())
            assertEquals(beforeTracks, dao.getTracksForBookSync(bookId))
            assertEquals(0, root.walkTopDown().count { it.isFile })
        } finally {
            permissionFile.delete()
            root.deleteRecursively()
        }
    }

    @Test
    fun `unavailable audio directory refuses before resolving or requesting audio`() = runBlocking {
        val bookId = "blocked-directory"
        seedBook(bookId)
        val root = File(context.cacheDir, "blocked-download-root")
        root.deleteRecursively()
        root.mkdirs()
        val blocker = File(root, OfflineDownloads.OFFLINE_AUDIO_DIR).apply { writeText("keep") }
        try {
            val requests = java.util.concurrent.atomic.AtomicInteger()
            val resolves = java.util.concurrent.atomic.AtomicInteger()
            val beforeBook = dao.getAudiobookById(bookId)
            val beforeTracks = dao.getTracksForBookSync(bookId)
            val fetcher = object : HttpFetcher() {
                override fun getSizedStreamResult(url: String, extraHeaders: Map<String, String>): SizedStreamResult {
                    requests.incrementAndGet()
                    return SizedStreamResult(200, SizedStream(ByteArray(256).inputStream(), 256L))
                }
            }
            val downloads = OfflineDownloads(
                dao, context, SourceCatalog(dao, emptyList(), LibraryImport(dao, context, emptyList())),
                fetcher = fetcher, filesDirOverride = root,
                streamUrlResolver = { resolves.incrementAndGet(); it },
                pacing = PacingPolicy(PacingParams(minPauseMillis = 0, maxPauseMillis = 0)),
                pauseFor = { },
            )

            val result = downloads.downloadAudiobookOffline(bookId)

            assertEquals(0, result.totalChapters)
            assertEquals(0, result.downloadedChapters)
            assertEquals(0, requests.get())
            assertEquals(0, resolves.get())
            assertEquals("keep", blocker.readText())
            assertEquals(beforeBook, dao.getAudiobookById(bookId))
            assertEquals(beforeTracks, dao.getTracksForBookSync(bookId))
            assertEquals(1, root.walkTopDown().count { it.isFile })
        } finally {
            root.deleteRecursively()
        }
    }

    private fun tracksOnDisk(bookId: String): Int =
        File(context.filesDir, OfflineDownloads.OFFLINE_AUDIO_DIR)
            .walkTopDown()
            .filter { it.isFile }
            .count()
}
