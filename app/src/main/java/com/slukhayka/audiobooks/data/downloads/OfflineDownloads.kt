package com.slukhayka.audiobooks.data.downloads

import android.content.Context
import android.util.Log
import com.slukhayka.audiobooks.data.catalog.SourceCatalog
import com.slukhayka.audiobooks.data.contentHashOf
import com.slukhayka.audiobooks.data.adoptSharedAudio
import com.slukhayka.audiobooks.data.sharedAudioOwnership
import kotlinx.coroutines.sync.withLock
import com.slukhayka.audiobooks.data.db.AudiobookDao
import com.slukhayka.audiobooks.data.db.SourceTrackEntity
import com.slukhayka.audiobooks.data.privacy.PacingPolicy
import com.slukhayka.audiobooks.data.source.HttpFetcher
import com.slukhayka.audiobooks.data.source.YouTubeTracks
import com.slukhayka.audiobooks.data.source.headersFor
import com.slukhayka.audiobooks.data.source.sourceIdForUrl
import com.slukhayka.audiobooks.data.source.downloadPermittedFor
import com.slukhayka.audiobooks.data.db.DownloadState
import com.slukhayka.audiobooks.data.imports.LibraryImport
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.ConcurrentHashMap

/**
 * ADR-0002 — Offline Downloads: the deep module that owns downloading Works
 * for offline play, removing downloads, and clearing the audio cache.
 *
 * DAG edge (ticket #139): Offline Downloads → [SourceCatalog] — a
 * catalogue-only Work's chapters live on its source page and are materialised
 * on demand through [SourceCatalog.getChaptersList], never a raw DAO read (a
 * raw read historically returned zero chapters and the Download button
 * silently did nothing). Stream-only refusal ([streamOnlyFor]) and
 * chapter-hash clearing behave exactly as they did before the split.
 *
 * Constructing the module performs NO network I/O; the download paths only
 * touch the network when the caller invokes them.
 */
class OfflineDownloads(
    private val dao: AudiobookDao,
    private val context: Context? = null,
    private val sourceCatalog: SourceCatalog,
    // ADR-0006: the download path performs no HTTP of its own — it consumes
    // the shared fetcher's stream method. Spec-38 (#252): the fetcher now
    // rides the browser identity (system WebView UA) and the privacy route,
    // so downloads look like ordinary browsing too — the old dedicated
    // «4read-Audio-Engine» agent was a fingerprint. Injectable so fixture
    // tests serve in-memory bytes with no network.
    private val fetcher: HttpFetcher = HttpFetcher(),
    // Spec-38 T5 (#257): the human rhythm lives in the privacy door's policy;
    // this loop only consumes it (a random pause, then a burst slot) and owns
    // no pacing thresholds of its own. Injectable so tests pin exact timing
    // with a seeded generator and a virtual clock.
    private val pacing: PacingPolicy = PacingPolicy(),
    private val nowMillis: () -> Long = System::currentTimeMillis,
    // The one suspension the rhythm costs. Injectable because the chapter
    // workers run on Dispatchers.IO — real time, invisible to a test
    // scheduler — so tests substitute a virtual pause (and, for cancellation,
    // an endless one) instead of sleeping.
    private val pauseFor: suspend (Long) -> Unit = { pauseMillis -> delay(pauseMillis) },
    // Spec 2026-08-26: a persisted YouTube watch URL resolves per-use to a
    // concrete audio stream URL before the fetch — the signed URL expires
    // (~6h) and is never stored. Identity for plain URLs; null (extraction
    // failed) fails the chapter honestly. Injectable so tests pin the seam.
    // ADR-0037 (spec-49 T1): the personal Source Audio Refusal. A book whose
    // ONLY audio sources are refused refuses the download up front — before
    // any pacing, fetch or file write; zero chapters from the pairing path
    // (which filters refused sources) returns the same honest refusal as
    // before. Default empty = inactive (tests keep the old behaviour).
    private val sourceAudioRefusal: StateFlow<Set<String>> = MutableStateFlow(emptySet()),
    // LAST: keeps every pre-existing positional call site valid.
    private val streamUrlResolver: suspend (String) -> String? = { url -> url },
    /** Local WebView cookies, scoped by [headersFor] to 4read audio hosts. */
    private val cookieProvider: () -> String = { "" },
    // The chapter workers historically ran on Dispatchers.IO (real time),
    // invisible to a test scheduler — so their burst-policy shared state raced
    // real threads under load. Injectable (default unchanged) so tests pin the
    // workers to a controlled dispatcher and make the rhythm deterministic.
    private val downloadDispatcher: CoroutineDispatcher = Dispatchers.IO,
    /**
     * JVM-test seam for the on-disk audio root: tests inject a temp dir,
     * production uses `filesDir`. Null (default) keeps every pre-existing
     * call site valid.
     */
    private val filesDirOverride: File? = null,
    /**
     * #527 — the persisted LIVE rules verdicts: a source that declares
     * `liveDownloadPermission` downloads only under a fresh ALLOWED record;
     * null (or no record) keeps it OFF. Sources without the fact are unaffected.
     * LAST: keeps every pre-existing positional call site valid.
     */
    private val downloadPermissions: com.slukhayka.audiobooks.data.source.SourceDownloadPermissionStore? = null,
    /**
     * #530 — the Source availability history (bounded cooldown + last
     * success). Null keeps every pre-existing call site valid and records
     * nothing.
     */
    private val sourceCooldown: com.slukhayka.audiobooks.data.editions.SourceCooldownStore? = null
) {

    /** Null when neither an override nor a Context is available. */
    private fun resolveBaseDir(): File? = filesDirOverride ?: context?.filesDir

    private fun downloadPermittedNow(sourceId: String): Boolean =
        sourceId !in sourceAudioRefusal.value &&
            downloadPermittedFor(sourceId, downloadPermissions, nowMillis())

    private class DownloadContentMismatchException : java.io.IOException("Download content mismatch")

    private fun ensureDownloadPermitted(sourceId: String, playable: SourceCatalog.PlayableChapter) {
        if (!sourceCatalog.isDownloadContentAllowed(playable)) throw DownloadContentMismatchException()
        if (!downloadPermittedNow(sourceId)) throw java.io.IOException("Download permission unavailable")
    }

    /**
     * One generation per book per queue start (#507): a late tail of a
     * cancelled run must never overwrite the terminal state of a restarted
     * queue. Every start/pause/cancel bumps; terminal writes check currency.
     */
    private val downloadSessionId = java.util.UUID.randomUUID().toString()
    private val downloadGenerations = java.util.concurrent.ConcurrentHashMap<String, Long>()

    private fun nextGeneration(bookId: String): Long =
        synchronized(resumeLock) {
            downloadGenerations.compute(bookId) { _, previous -> (previous ?: 0L) + 1L }!!
        }

    private fun isCurrentGeneration(bookId: String, generation: Long): Boolean =
        downloadGenerations[bookId] == generation

    private val recoveryPrefs by lazy {
        context?.getSharedPreferences("offline_download_recovery", Context.MODE_PRIVATE)
    }

    /**
     * The exact 4read recovery operation, persisted without a Room migration.
     * A browser recovery is only allowed to continue this explicit queue; it
     * must not restart unrelated or already-downloaded chapters.
     */
    data class BrowserRefreshQueue(
        val bookId: String,
        val sourceId: String,
        val failedChapterIds: Set<String>,
        val pendingChapterIds: Set<String>,
        val recoveryConfirmed: Boolean
    )

    /** A 4read queue survives Activity/process recreation without a schema change. */
    fun hasPendingBrowserRefresh(bookId: String): Boolean =
        pendingBrowserRefresh(bookId) != null

    fun pendingBrowserRefresh(bookId: String): BrowserRefreshQueue? {
        val prefs = recoveryPrefs ?: return null
        if (prefs.getString("4read_${bookId}_source", null) != "4read") return null
        val pending = prefs.getStringSet("4read_${bookId}_pending", emptySet()).orEmpty()
        if (pending.isEmpty()) return null
        return BrowserRefreshQueue(
            bookId = bookId,
            sourceId = "4read",
            failedChapterIds = prefs.getStringSet("4read_${bookId}_failed", emptySet()).orEmpty(),
            pendingChapterIds = pending,
            recoveryConfirmed = prefs.getBoolean("4read_${bookId}_recovered", false)
        )
    }

    fun clearPendingBrowserRefresh(bookId: String) {
        recoveryPrefs?.edit()
            ?.remove("4read_$bookId") // v1.3.7 and earlier: no resumable context
            ?.remove("4read_${bookId}_source")
            ?.remove("4read_${bookId}_failed")
            ?.remove("4read_${bookId}_pending")
            ?.remove("4read_${bookId}_recovered")
            ?.apply()
    }

    private fun markPendingBrowserRefresh(
        bookId: String,
        failedChapterIds: Set<String>,
        pendingChapterIds: Set<String>
    ) {
        recoveryPrefs?.edit()
            ?.putString("4read_${bookId}_source", "4read")
            ?.putStringSet("4read_${bookId}_failed", failedChapterIds)
            ?.putStringSet("4read_${bookId}_pending", pendingChapterIds)
            ?.putBoolean("4read_${bookId}_recovered", false)
            ?.apply()
    }

    /** Browser recovery is the explicit gate before a paused 4read queue may resume. */
    fun confirmBrowserRefresh(bookId: String) {
        if (pendingBrowserRefresh(bookId) != null) {
            recoveryPrefs?.edit()?.putBoolean("4read_${bookId}_recovered", true)?.apply()
        }
    }

    /** Continues only the persisted 4read queue after explicit WebView recovery. */
    suspend fun resumePendingBrowserRefresh(bookId: String): OfflineDownloadResult? {
        cancelAutoDownload()
        val queue = pendingBrowserRefresh(bookId) ?: return null
        if (!queue.recoveryConfirmed) {
            return OfflineDownloadResult(
                downloadedChapters = 0,
                totalChapters = queue.pendingChapterIds.size,
                requiresBrowserRefresh = true
            )
        }
        return downloadAudiobookOffline(bookId, queue.pendingChapterIds)
    }

    /**
     * Outcome of an offline download attempt. `totalChapters == 0` means no
     * audio could be found at all (the caller shows a "no audio" message);
     * `downloadedChapters` counts how many chapters were freshly fetched from
     * the network, `reusedChapters` counts URL-deduped (no network), and
     * `sharedChapters` counts hash-deduped (shared file) chapters. `failedChapters`
     * is derived.
     */
    data class OfflineDownloadResult(
        val downloadedChapters: Int,
        val totalChapters: Int,
        val sharedChapters: Int = 0,
        val reusedChapters: Int = 0,
        /** 4read returned no usable stream; the user must refresh in WebView. */
        val requiresBrowserRefresh: Boolean = false
    ) {
        val failedChapters: Int get() = totalChapters - downloadedChapters - sharedChapters - reusedChapters
    }

    /** #392 — estimated total size for UI before download. */
    data class EstimatedSize(
        val totalBytes: Long?,
        val isApproximate: Boolean,
        val knownCount: Int,
        val totalCount: Int
    )

    /** #392 — live bytes progress during download (chapters + MB). */
    data class DownloadBytesProgress(
        val completedChapters: Int,
        val totalChapters: Int,
        val downloadedBytes: Long,
        val totalBytes: Long?,
        val isApproximate: Boolean
    )

    private val _downloadBytesProgress = MutableStateFlow<Map<String, DownloadBytesProgress>>(emptyMap())
    val downloadBytesProgress: StateFlow<Map<String, DownloadBytesProgress>> = _downloadBytesProgress

    // #394 — active download jobs per bookId, for pause / cancel.
    private val _activeDownloadJobs = MutableStateFlow<Map<String, Job>>(emptyMap())

    // #2062 — the separate auto next-chapter job never enters the manual
    // queue map, so manual pause/cancel state stays untouched; it does occupy
    // the one-download slot and yields when a manual download starts.
    private data class AutoDownloadHandle(
        val bookId: String,
        val chapterId: String,
        val job: Job
    )
    private var activeAutoDownload: AutoDownloadHandle? = null
    private val autoDownloadLock = Any()

    private fun hasActiveManualJob(): Boolean =
        _activeDownloadJobs.value.values.any { it.isActive }

    /** A manual download start yields the separate auto next-chapter job. */
    fun cancelAutoDownload() {
        synchronized(autoDownloadLock) { activeAutoDownload?.job?.cancel() }
    }

    private fun cancelAutoDownloadForBook(bookId: String): Job? =
        synchronized(autoDownloadLock) {
            val active = activeAutoDownload
            if (active != null && active.bookId == bookId) {
                active.job.cancel()
                active.job
            } else {
                null
            }
        }

    /**
     * #394 — Register an externally-launched download job. The ViewModel calls
     * this after `viewModelScope.launch { downloadAudiobookOffline(...) }` so
     * that [pauseDownload] and [cancelDownload] can cancel it.
     */
    fun registerDownloadJob(bookId: String, job: Job) {
        while (true) {
            val current = _activeDownloadJobs.value
            if (_activeDownloadJobs.compareAndSet(current, current + (bookId to job))) return
        }
    }

    /** #394 — Unregister a download job (called in the finally block). */
    fun unregisterDownloadJob(bookId: String, job: Job): Boolean {
        while (true) {
            val current = _activeDownloadJobs.value
            if (current[bookId] !== job) return false
            if (_activeDownloadJobs.compareAndSet(current, current - bookId)) return true
        }
    }

    private suspend fun computeHash(file: File): String? = try {
        FileInputStream(file).use { contentHashOf(it) }
    } catch (e: Exception) {
        Log.w("OfflineDownloads", "hash failed for ${file.name}: ${e.message}")
        null
    }

    /** The burst budget is per domain (spec-38 T5); a URL that refuses to
     *  parse counts as its own domain rather than bypassing the gate. */
    private fun domainOf(url: String): String = try {
        java.net.URI(url).host ?: url
    } catch (_: Exception) {
        url
    }

    private val estimatedSizes = ConcurrentHashMap<String, EstimatedSize>()

    /** #392 — optional size preview; never a prerequisite for downloading audio. */
    suspend fun estimateOfflineSize(bookId: String): EstimatedSize = estimateOfflineSize(bookId, chapterIds = null)

    /**
     * #396 — the size of ONLY the selected chapters (`null` = the whole book),
     * so the selective bar can price «Завантажити обрані (N) • X МБ» honestly.
     */
    suspend fun estimateOfflineSize(bookId: String, chapterIds: Set<String>?): EstimatedSize = withContext(downloadDispatcher) {
        val book = dao.getAudiobookById(bookId)
        val sourceId = book?.let { sourceIdForUrl(it.sourceUrl) } ?: "unknown"
        val playable = try {
            // Download-path seam (see downloadAudiobookOffline): the lock is
            // playback doctrine — the estimate must still see remote chapters.
            sourceCatalog.getPlayableChapters(bookId, applyLocalLock = false)
        } catch (_: Exception) { emptyList() }
            .let { chapters -> if (chapterIds == null) chapters else chapters.filter { it.chapter.id in chapterIds } }
        if (playable.isEmpty()) return@withContext EstimatedSize(null, isApproximate = false, knownCount = 0, totalCount = 0)
        var total: Long = 0
        var known = 0
        for (pc in playable) {
            val url = pc.track?.url ?: continue
            if (!url.startsWith("http")) continue
            val trackSourceId = pc.sourceId ?: sourceId
            // A size preview is preparation for a download, not permission to
            // probe a refused/stream-only source. Recheck each selected source.
            if (!downloadPermittedNow(trackSourceId)) continue
            val len = try { fetcher.headContentLength(url, headersFor(trackSourceId, url)) } catch (_: Exception) { null }
            if (len != null && len >= 0) {
                total += len
                known++
            }
        }
        val estimate = if (known == 0) EstimatedSize(null, isApproximate = false, knownCount = 0, totalCount = playable.size)
        else EstimatedSize(total, isApproximate = known < playable.size, knownCount = known, totalCount = playable.size)
        // The whole-book estimate is cached; a subset is a transient preview.
        if (chapterIds == null) estimatedSizes[bookId] = estimate
        return@withContext estimate
    }

    suspend fun downloadAudiobookOffline(bookId: String): OfflineDownloadResult {
        cancelAutoDownload()
        return downloadAudiobookOffline(bookId, requestedChapterIds = null)
    }

    /**
     * #396 — downloads ONLY the selected chapters (by chapter id) through the
     * same pipeline (URL/hash dedup, pacing, private route). A repeated call
     * with other ids adds them without re-downloading finished Source Tracks.
     */
    suspend fun downloadSelectedChapters(bookId: String, chapterIds: Set<String>): OfflineDownloadResult {
        cancelAutoDownload()
        return downloadAudiobookOffline(bookId, requestedChapterIds = chapterIds)
    }

    /**
     * #2062 — voluntary next-chapter auto-download seam. It launches on its
     * own slot and yields to every manual download; [eligible] is checked at
     * the trigger and again at the actual start and before the request.
     */
    fun triggerNextChapterAutoDownload(
        bookId: String,
        chapterId: String,
        scope: CoroutineScope,
        eligible: () -> Boolean
    ): Job? {
        if (bookId.isBlank() || chapterId.isBlank() || !eligible()) return null
        synchronized(autoDownloadLock) {
            val current = activeAutoDownload
            if (current != null && current.job.isActive) {
                if (current.bookId == bookId && current.chapterId == chapterId) return null
                current.job.cancel()
            }
            val job = scope.launch(Dispatchers.IO, start = CoroutineStart.LAZY) {
                try {
                    downloadAudiobookOffline(
                        bookId,
                        requestedChapterIds = setOf(chapterId),
                        autoMode = true,
                        autoEligibility = eligible
                    )
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    Log.w("OfflineDownloads", "auto next chapter failed: ${failure.message}")
                }
            }
            activeAutoDownload = AutoDownloadHandle(bookId, chapterId, job)
            job.invokeOnCompletion {
                synchronized(autoDownloadLock) {
                    if (activeAutoDownload?.job === job) activeAutoDownload = null
                }
            }
            job.start()
            return job
        }
    }

    // A bounded cancel can unregister a socket read before it actually exits.
    // Count the writers themselves, including any superseded generation.
    private val writers = mutableMapOf<String, Int>()
    private val removing = mutableSetOf<String>()

    private suspend fun downloadAudiobookOffline(
        bookId: String,
        requestedChapterIds: Set<String>?,
        autoMode: Boolean = false,
        autoEligibility: (() -> Boolean)? = null
    ): OfflineDownloadResult {
        synchronized(writers) {
            if (bookId in removing) return OfflineDownloadResult(0, 0)
            writers[bookId] = (writers[bookId] ?: 0) + 1
        }
        try {
            return writeOfflineDownload(bookId, requestedChapterIds, autoMode, autoEligibility)
        } finally {
            synchronized(writers) {
                val left = writers.getValue(bookId) - 1
                if (left == 0) writers.remove(bookId) else writers[bookId] = left
            }
        }
    }

    private suspend fun writeOfflineDownload(
        bookId: String,
        requestedChapterIds: Set<String>?,
        autoMode: Boolean = false,
        autoEligibility: (() -> Boolean)? = null
    ): OfflineDownloadResult {
        val streamOnlyBook = dao.getAudiobookById(bookId)
        fun autoEligibleNow(): Boolean = autoEligibility?.invoke() == true
        fun ensureAutoEligible() {
            if (autoMode && !autoEligibleNow()) throw CancellationException("Auto download ineligible")
        }
        if (autoMode) {
            if (!autoEligibleNow() || hasActiveManualJob()) return OfflineDownloadResult(0, 0)
            if (streamOnlyBook == null) return OfflineDownloadResult(0, 0)
            if (streamOnlyBook.downloadState == DownloadState.DOWNLOADING ||
                streamOnlyBook.downloadState == DownloadState.PAUSED ||
                hasPendingBrowserRefresh(bookId)
            ) {
                return OfflineDownloadResult(0, 0)
            }
        }
        // ADR-0037 — the refusal refuses the download up front, before any
        // pacing, fetch or file write. The pairing path below already
        // excludes refused sources; this early verdict makes the reason
        // visible in the log instead of a silent zero-chapter pass.
        val refused = sourceAudioRefusal.value
        if (refused.isNotEmpty() && streamOnlyBook != null) {
            val bookSources = dao.getSourcesForBookSync(bookId)
            val bookSourceIds = (bookSources.map { it.type } +
                listOfNotNull(
                    sourceIdForUrl(streamOnlyBook.sourceUrl)
                        .takeIf { streamOnlyBook.sourceUrl.isNotBlank() }
                )).filter { it.isNotBlank() && it != "local" }.distinct()
            if (bookSourceIds.isNotEmpty() && bookSourceIds.all { it in refused }) {
                Log.w(
                    "OfflineDownloads",
                    "downloadAudiobookOffline refused: book $bookId audio sources $bookSourceIds are refused (ADR-0037)"
                )
                return OfflineDownloadResult(0, 0)
            }
        }

        // Use the fallback-fetching catalog chapter fetch (chapters + their
        // tracks), NOT a raw Room read: a catalogue book's chapters live on
        // its source page and are materialised on demand. Previously the raw
        // read returned 0 chapters for any book whose page had never been
        // opened/played, and the method silently returned — the Download
        // button did nothing (observed on-device: 183 of 214 books had no
        // chapters in Room). ADR-0007: the download loop consumes the
        // chapter→track pairing and writes ONLY the track rows.
        // The #472 local lock is a PLAYBACK doctrine (play what is on disk,
        // report the rest honestly). The download queue is the explicit
        // listener action that must still SEE the remote chapters — with the
        // lock on, a partially downloaded book's browser-refresh resume found
        // zero chapters to fetch (regression caught by the 4read resume test).
        val allChapters = sourceCatalog.getPlayableChapters(bookId, applyLocalLock = false)
        val playable = requestedChapterIds?.let { requested ->
            allChapters.filter { it.chapter.id in requested }
        } ?: allChapters
        val total = playable.size
        if (total == 0) {
            Log.w("OfflineDownloads", "downloadAudiobookOffline: no chapters found for bookId=$bookId")
            return OfflineDownloadResult(0, 0)
        }
        // The selected PlayableChapter carries the physical Source identity,
        // so a direct secondary Source cannot accidentally inherit the
        // primary book row's Referer or stream-only policy.
        val sourceId = playable.firstOrNull()?.sourceId
            ?: streamOnlyBook?.let { sourceIdForUrl(it.sourceUrl) }
            ?: "unknown"
        // #527 — stream-only/scam sources are always refused; a source with the
        // live-permission fact needs a FRESH ALLOWED verdict (fail closed).
        if (!downloadPermittedNow(sourceId)) {
            Log.w("OfflineDownloads", "downloadAudiobookOffline refused: no download permission for $sourceId")
            return OfflineDownloadResult(0, 0)
        }
        if (autoMode) {
            val only = playable.singleOrNull() ?: return OfflineDownloadResult(0, 0)
            if (requestedChapterIds?.size != 1 ||
                sourceId == "local" ||
                only.track?.url?.startsWith("http") != true ||
                !sourceCatalog.isDownloadContentAllowed(only) ||
                !autoEligibleNow() ||
                hasActiveManualJob()
            ) {
                return OfflineDownloadResult(0, 0)
            }
            val currentBook = dao.getAudiobookById(bookId) ?: return OfflineDownloadResult(0, 0)
            if (currentBook.downloadState == DownloadState.DOWNLOADING ||
                currentBook.downloadState == DownloadState.PAUSED ||
                hasPendingBrowserRefresh(bookId)
            ) {
                return OfflineDownloadResult(0, 0)
            }
            val existingPath = only.track?.localFilePath
            if (only.track?.isDownloaded == true && existingPath != null) {
                val existingFile = File(existingPath)
                if (existingFile.isFile && existingFile.length() > READY_FILE_MIN_BYTES) {
                    return OfflineDownloadResult(0, 0)
                }
            }
        }

        // Phase 2.5 hotfix (SF-004 / SEC-008): the previous /sdcard fallback
        // was unreachable on Android 11+ scoped storage and would have failed
        // at runtime. The app always constructs this module with a real
        // Context, so fail loudly when it isn't there.
        val baseDir = resolveBaseDir() ?: run {
            Log.e("OfflineDownloads", "downloadAudiobookOffline called without Context; aborting")
            if (!autoMode) {
                dao.updateDownloadStateWithState(bookId, isDownloaded = false, progress = 0f, state = DownloadState.IDLE)
            }
            return OfflineDownloadResult(0, 0)
        }
        // Phase 2.5 hotfix (HI-002 / PERF-015): the cache size reader and
        // clearer look at filesDir/audio_downloads while this method wrote
        // to filesDir/audiobooks, so Clear Cache never cleared anything.
        // Align every component on the same constant directory name.
        val audioDir = File(baseDir, OFFLINE_AUDIO_DIR)
        if (!runCatching { (audioDir.isDirectory || audioDir.mkdirs()) && audioDir.canWrite() }.getOrDefault(false)) {
            Log.w("OfflineDownloads", "downloadAudiobookOffline: audio directory unavailable")
            return OfflineDownloadResult(0, 0)
        }

        // #507 — this run owns terminal state only while its generation is
        // current; pause/cancel/restart bump the counter first.
        currentCoroutineContext().ensureActive()
        if (autoMode && !autoEligibleNow()) return OfflineDownloadResult(0, 0)
        val generation = nextGeneration(bookId)
        suspend fun ensureCurrentRun() {
            currentCoroutineContext().ensureActive()
            if (!isCurrentGeneration(bookId, generation)) throw CancellationException("Superseded download")
        }

        val resumeFiles = deleteTemporaryFilesForBook(bookId, generation, collectResumeFiles = true)
        ensureCurrentRun()
        val readyCount = AtomicInteger(0)
        val successCount = AtomicInteger(0)
        val sharedCount = AtomicInteger(0)
        val reusedCount = AtomicInteger(0)
        val browserRefreshRequired = AtomicInteger(0)
        val browserFailedChapterIds = ConcurrentHashMap.newKeySet<String>()
        val browserPendingChapterIds = ConcurrentHashMap.newKeySet<String>()
        // A browser-backed 4read refresh is a user-visible recovery step. Run
        // its queue serially and stop scheduling new chapters after the first
        // failed request, leaving the completed tracks intact for a later
        // retry. Direct sources keep the existing bounded parallelism.
        val semaphore = Semaphore(if (sourceId == "4read") 1 else 3)

        // The card may already have a size preview. Do not block audio on a
        // serial HEAD sweep: one slow request per chapter can delay start for minutes.
        val estimated = estimatedSizes[bookId]?.takeIf { it.totalCount == total }
            ?: EstimatedSize(null, false, 0, total)
        ensureCurrentRun()
        val estimatedTotalBytes = estimated.totalBytes
        val isApproximate = estimated.isApproximate
        val downloadedBytes = AtomicLong(0)
        if (!autoMode) {
            _downloadBytesProgress.value = _downloadBytesProgress.value + (bookId to DownloadBytesProgress(0, total, 0, estimatedTotalBytes, isApproximate))
        }

        // #531 — the cross-source resume rule, evaluated BEFORE any file write.
        // A ready file is addressed by Edition + chapter (never by the source
        // that wrote it), so chapters already on disk are kept and only the
        // MISSING ones are requested. A chapter set that spans more than one
        // Edition is an unsafe mapping: NOTHING is written and the work pauses
        // honestly instead of mixing two narrations into one Edition.
        val editionIds = playable.mapNotNull { it.chapter.editionId }.distinct()
        val mappingSafe = editionIds.size <= 1
        val resumePlan = com.slukhayka.audiobooks.data.editions.CrossSourceResumePolicy.plan(
            readyChapterIndexes = playable
                .filter { pair ->
                    val readyFile = File(audioDir, "${pair.chapter.id}.mp3")
                    readyFile.exists() && readyFile.length() > READY_FILE_MIN_BYTES
                }
                .map { it.chapter.chapterIndex }
                .toSet(),
            requiredChapterIndexes = playable.map { it.chapter.chapterIndex },
            sameEdition = mappingSafe,
            chapterMappingSafe = mappingSafe
        )
        if (resumePlan.decision == com.slukhayka.audiobooks.data.editions.ResumeDecision.PAUSE_INCOMPATIBLE) {
            Log.w(
                "OfflineDownloads",
                "downloadAudiobookOffline paused: chapter mapping spans ${editionIds.size} " +
                    "editions for bookId=$bookId"
            )
            if (!autoMode) {
                dao.updateDownloadStateWithState(
                    bookId,
                    isDownloaded = false,
                    progress = 0f,
                    state = DownloadState.PAUSED
                )
            }
            return OfflineDownloadResult(0, 0)
        }

        if (!autoMode) {
            dao.updateDownloadStateWithState(bookId, isDownloaded = false, progress = 0f, state = DownloadState.DOWNLOADING)
        }

        try {
            coroutineScope {
                val scheduled = mutableListOf<Deferred<Unit>>()
                playable.forEach { playableChapter ->
                    // A semaphore limits concurrency but does not guarantee the
                    // acquire order of already-scheduled coroutines. 4read must
                    // stop at the first session-gated chapter, so chain only its
                    // jobs in source order. Direct sources keep their three-way
                    // bounded parallelism.
                    val previous = if (sourceId == "4read") scheduled.lastOrNull() else null
                    scheduled += async(downloadDispatcher) {
                        previous?.await()
                        semaphore.withPermit {
                            val job = currentCoroutineContext()[Job]
                            fun currentAttempt() = job?.isActive != false && isCurrentGeneration(bookId, generation)
                            val chapter = playableChapter.chapter
                            val track = playableChapter.track
                            val targetFile = File(audioDir, "${chapter.id}.mp3")
                            ensureCurrentRun()
                            ensureAutoEligible()
                            val tempFile = File(audioDir, "${chapter.id}.mp3.${downloadSessionId}.${generation}.tmp")
                            var chapterOk = false
                            var publishedFreshBytes = false
                            var isReused = false
                            var isShared = false
                            var computedHash: String? = null
                            var resumeEtag: String? = null

                            // Once 4read tells us that the browser session is
                            // stale, pause the remaining queue. Already completed
                            // tracks remain valid and the next explicit attempt
                            // resumes from the first failed chapter.
                            if (sourceId == "4read" && browserRefreshRequired.get() == 1) {
                                browserPendingChapterIds += chapter.id
                                ensureCurrentRun()
                                if (!autoMode) {
                                    dao.updateDownloadState(
                                        bookId,
                                        isDownloaded = false,
                                        progress = readyCount.get().toFloat() / total
                                    )
                                }
                                return@withPermit
                            }

                            try {
                                // A chapter without a track (per-source topology
                                // mismatch) has nothing to download — stays failed.
                                if (track == null) {
                                    // A topology failure is not proof that a browser
                                    // session is stale, so it stays an honest failure.
                                } else if (targetFile.exists() && targetFile.length() > 100) {
                                    // Already downloaded and verified (minimal-size check).
                                    chapterOk = true
                                    if (tempFile.exists()) {
                                        try { tempFile.delete() } catch (_: Exception) {}
                                    }
                                    // Ensure hash is stored for future dedup (spec-37 T2).
                                    if (track.contentHash == null) computedHash = computeHash(targetFile)
                                } else {
                                    // Check URL-based reuse before network (spec-37 T2).
                                    val existingByUrl = dao.getDownloadedTrackByUrl(track.url)
                                    if (existingByUrl != null && dao.adoptSharedAudio(
                                            track,
                                            existingByUrl,
                                            afterCommit = { path ->
                                                LocalCopyFreshness.record(bookId, track.id, path)
                                            }
                                        ) {
                                            ensureCurrentRun()
                                            ensureDownloadPermitted(playableChapter.sourceId ?: sourceId, playableChapter)
                                        }) {
                                        chapterOk = true
                                        isReused = true
                                        val existingHash = existingByUrl.contentHash
                                            ?: computeHash(File(requireNotNull(existingByUrl.localFilePath)))
                                        if (existingHash != null) {
                                            ensureCurrentRun()
                                            dao.updateTrackContentHash(track.id, existingHash)
                                        }
                                        if (tempFile.exists()) {
                                            try { tempFile.delete() } catch (_: Exception) {}
                                        }
                                    } else {
                                        // Need to download — ensure stale files are gone.
                                        if (tempFile.exists()) {
                                            try { tempFile.delete() } catch (_: Exception) {}
                                        }
                                        // #387: adopt a kept partial from a previous run
                                        // under this run's session temp. The resume temp
                                        // is keyed by chapter AND track url, never ends
                                        // with `.tmp` (pause/cancel cleanup untouched),
                                        // and can be claimed only by its snapshot.
                                        val resumeName = DownloadResumePolicy.resumeTempName(chapter.id, track.url)
                                        val partial = resumeFiles[chapter.id]?.find { it.file.name == resumeName }
                                        val adopted = partial?.adopt(tempFile, ::currentAttempt)
                                        resumeEtag = adopted?.second
                                        var resumeFrom = adopted?.first ?: 0L
                                        // Spec 2026-08-26: YouTube watch URLs resolve
                                        // right before the fetch; null = honest
                                        // failed chapter (never a fabricated file).
                                        val trackSourceId = playableChapter.sourceId ?: sourceId
                                        ensureDownloadPermitted(trackSourceId, playableChapter)
                                        val streamUrl = runCatching { streamUrlResolver(track.url) }
                                            .onFailure { Log.w("OfflineDownloads", "resolve failed for ${track.url}: ${it.message}") }
                                            .getOrNull()
                                            ?: track.url.takeIf { !YouTubeTracks.isYouTubeWatchUrl(it) }
                                        if (streamUrl != null && streamUrl.startsWith("http")) {
                                            // Spec-38 T5 (#257): the human rhythm —
                                            // every fresh fetch first waits a random
                                            // pause from the policy range (never
                                            // zero), then asks the policy for a
                                            // burst slot on the track's domain. A
                                            // refusal costs another policy pause;
                                            // this loop owns no thresholds. The
                                            // pause is a suspension point, so a
                                            // cancel during it aborts promptly.
                                            pauseFor(pacing.nextPauseMillis())
                                            while (!pacing.allowsRequest(domainOf(streamUrl), nowMillis())) {
                                                pauseFor(pacing.nextPauseMillis())
                                            }
                                            // Consent can expire or be withdrawn while pacing suspends.
                                            // Do not open even a Range request after that point.
                                            ensureCurrentRun()
                                            ensureAutoEligible()
                                            ensureDownloadPermitted(trackSourceId, playableChapter)
                                            val headers = headersFor(trackSourceId, streamUrl, cookieProvider())
                                            // #387: a kept partial resumes through Range —
                                            // the 206 slice appends and verifies against
                                            // its own total. A 200/mismatched 206 falls
                                            // back to the fresh path below; a transport
                                            // failure keeps the partial and fails honest.
                                            var appendCopy = false
                                            var expectedOverride: Long? = null
                                            var rangeEndExclusive: Long? = null
                                            var rangeKeptFailure = false
                                            val response: HttpFetcher.SizedStreamResult
                                            if (resumeFrom > 0) {
                                                val ranged = fetcher.getRangeStream(
                                                    streamUrl,
                                                    headers + mapOf("Range" to "bytes=$resumeFrom-", "If-Range" to requireNotNull(resumeEtag))
                                                )
                                                val decision = ranged?.let {
                                                    DownloadResumePolicy.decide(resumeFrom, it.status, it.contentRange, resumeEtag, it.etag)
                                                }
                                                if (ranged != null && decision is DownloadResumePolicy.Decision.Resume) {
                                                    response = HttpFetcher.SizedStreamResult(
                                                        206,
                                                        HttpFetcher.SizedStream(ranged.stream, -1, ranged.etag)
                                                    )
                                                    expectedOverride = decision.totalBytes
                                                    rangeEndExclusive = decision.endBytes + 1
                                                    appendCopy = true
                                                } else {
                                                    try { ranged?.stream?.close() } catch (_: Exception) {}
                                                    if (ranged == null) {
                                                        stashResumeTemp(tempFile, chapter.id, track.url, resumeEtag)
                                                        Log.w(
                                                            "OfflineDownloads",
                                                            "Resume probe failed for chapter ${chapter.id}: " +
                                                                "kept $resumeFrom bytes for the next run"
                                                        )
                                                        chapterOk = false
                                                        rangeKeptFailure = true
                                                        response = HttpFetcher.SizedStreamResult(0, null)
                                                    } else {
                                                        try { tempFile.delete() } catch (_: Exception) {}
                                                        resumeFrom = 0
                                                        ensureAutoEligible()
                                                        ensureDownloadPermitted(trackSourceId, playableChapter)
                                                        response = fetcher.getSizedStreamResult(streamUrl, headers)
                                                    }
                                                }
                                            } else {
                                                // Spec-37 T1: use the sized transport so the
                                                // declared Content-Length can be verified.
                                                response = fetcher.getSizedStreamResult(streamUrl, headers)
                                            }
                                            val sized = response.sizedStream
                                            if (sized != null) resumeEtag = DownloadResumePolicy.strongEtag(sized.etag)
                                            if (sized != null) {
                                                var streamClosed = false
                                                var oversizedRange = false
                                                try {
                                                    (if (appendCopy) sized.stream else BufferedInputStream(sized.stream, 65536)).use { input ->
                                                        BufferedOutputStream(
                                                            if (appendCopy) FileOutputStream(tempFile, true)
                                                            else tempFile.outputStream(),
                                                            65536
                                                        ).use { output ->
                                                            val buffer = ByteArray(65536)
                                                            var copiedBytes = if (appendCopy) resumeFrom else 0L
                                                            while (true) {
                                                                // Probe at most one byte beyond the declared slice.
                                                                val limit = rangeEndExclusive?.let {
                                                                    minOf(buffer.size.toLong(), it - copiedBytes + 1).toInt()
                                                                } ?: buffer.size
                                                                val read = input.read(buffer, 0, limit)
                                                                ensureCurrentRun()
                                                                if (read == -1) break
                                                                if (rangeEndExclusive?.let { read.toLong() > it - copiedBytes } == true) {
                                                                    oversizedRange = true
                                                                    throw java.io.IOException("Range body exceeds declared end")
                                                                }
                                                                output.write(buffer, 0, read)
                                                                copiedBytes += read
                                                            }
                                                            output.flush()
                                                        }
                                                    }
                                                    streamClosed = true
                                                    try { sized.stream.close() } catch (_: Exception) {}
                                                    ensureCurrentRun()
                                                    val expected = expectedOverride ?: sized.contentLength
                                                    val actual = tempFile.length()
                                                    // EOF ends a slice, not necessarily the representation.
                                                    val unknownResumeTotal = appendCopy && expectedOverride == null
                                                    val valid = if (unknownResumeTotal) {
                                                        false
                                                    } else if (expected != null && expected >= 0) {
                                                        actual == expected
                                                    } else {
                                                        actual > 100L
                                                    }
                                                    if (valid) {
                                                        // Keep uncommitted audio under this generation's temp
                                                        // name throughout hashing and database lookups.
                                                        computedHash = computeHash(tempFile)
                                                        val duplicate = computedHash?.let { hash ->
                                                            ensureCurrentRun()
                                                            dao.getTrackByContentHash(hash)
                                                        }
                                                        ensureCurrentRun()
                                                        ensureDownloadPermitted(trackSourceId, playableChapter)
                                                        if (duplicate != null && duplicate.localFilePath != targetFile.absolutePath &&
                                                            dao.adoptSharedAudio(
                                                                track,
                                                                duplicate,
                                                                afterCommit = { path ->
                                                                    LocalCopyFreshness.record(bookId, track.id, path)
                                                                }
                                                            ) {
                                                                ensureCurrentRun()
                                                                ensureDownloadPermitted(trackSourceId, playableChapter)
                                                            }) {
                                                            tempFile.delete()
                                                            isShared = true
                                                            chapterOk = true
                                                        } else {
                                                            chapterOk = sharedAudioOwnership.withLock {
                                                                ensureCurrentRun()
                                                                if (targetFile.exists() && dao.getTracksByFilePath(targetFile.absolutePath).any { it.id != track.id }) {
                                                                    throw java.io.IOException("Audio file already shared")
                                                                }
                                                                synchronized(resumeLock) {
                                                                    if (!isCurrentGeneration(bookId, generation)) {
                                                                        throw CancellationException("Superseded download")
                                                                    }
                                                                    ensureDownloadPermitted(trackSourceId, playableChapter)
                                                                    if (targetFile.exists()) targetFile.delete()
                                                                    if (!tempFile.renameTo(targetFile)) {
                                                                        throw java.io.IOException("Could not publish downloaded audio")
                                                                    }
                                                                    val length = targetFile.length()
                                                                    val ready = length > 100 && (expected == null || expected < 0 || length == expected)
                                                                    if (!ready || !sourceCatalog.isDownloadContentAllowed(playableChapter)) {
                                                                        targetFile.delete()
                                                                        false
                                                                    } else {
                                                                        publishedFreshBytes = true
                                                                        true
                                                                    }
                                                                }
                                                            }
                                                        }
                                                    } else {
                                                        if (unknownResumeTotal || (expected != null && actual in 1 until expected)) {
                                                            stashResumeTemp(tempFile, chapter.id, track.url, resumeEtag)
                                                        } else {
                                                            try { tempFile.delete() } catch (_: Exception) {}
                                                        }
                                                        Log.w(
                                                            "OfflineDownloads",
                                                            "Verification failed for ${chapter.id}: expected=$expected actual=$actual"
                                                        )
                                                        chapterOk = false
                                                    }
                                                } catch (e: CancellationException) {
                                                    stashResumeTemp(tempFile, chapter.id, track.url, resumeEtag)
                                                    runCatching { sized.stream.close() }
                                                    throw e
                                                } catch (e: Exception) {
                                                    Log.w("OfflineDownloads", "Download failed for chapter ${chapter.id}: ${e.message}")
                                                    if (oversizedRange) {
                                                        // The response contradicted its slice. Retain only the prior prefix.
                                                        java.io.RandomAccessFile(tempFile, "rw").use { it.setLength(resumeFrom) }
                                                    }
                                                    if (e is DownloadContentMismatchException) {
                                                        tempFile.delete()
                                                    } else {
                                                        stashResumeTemp(tempFile, chapter.id, track.url, resumeEtag)
                                                    }
                                                    if (!streamClosed) {
                                                        try { sized.stream.close() } catch (_: Exception) {}
                                                    }
                                                    chapterOk = false
                                                }
                                            } else if (!rangeKeptFailure) {
                                                if (tempFile.exists()) {
                                                    try { tempFile.delete() } catch (_: Exception) {}
                                                }
                                                chapterOk = false
                                                if (sourceId == "4read" && response.status in setOf(403, 404)) {
                                                    browserRefreshRequired.set(1)
                                                    browserFailedChapterIds += chapter.id
                                                    browserPendingChapterIds += chapter.id
                                                }
                                            }
                                        } else {
                                            // #387: an unresolvable URL keeps an adopted
                                            // partial (nothing was fetched to contradict
                                            // it) instead of deleting it.
                                            stashResumeTemp(tempFile, chapter.id, track.url, resumeEtag)
                                            chapterOk = false
                                        }
                                    }
                                }
                            } catch (e: CancellationException) {
                                // Spec-38 T5 (#257): a cancel during a pacing pause
                                // (or mid-stream) must stop the loop honestly, not
                                // be miscounted as a failed chapter. The partial
                                // stays as a resume temp for the next run.
                                stashResumeTemp(tempFile, chapter.id, track?.url, resumeEtag)
                                throw e
                            } catch (e: Exception) {
                                Log.w("OfflineDownloads", "Download failed for chapter ${chapter.id}: ${e.message}")
                                if (e is DownloadContentMismatchException) {
                                    tempFile.delete()
                                    chapterOk = false
                                } else {
                                    stashResumeTemp(tempFile, chapter.id, track?.url, resumeEtag)
                                }
                            }

                            if (chapterOk && !isReused && !isShared && !publishedFreshBytes &&
                                !sourceCatalog.isDownloadContentAllowed(playableChapter)) {
                                chapterOk = false
                            }
                            ensureCurrentRun()
                            if (!isReused && !isShared && track != null) {
                                sharedAudioOwnership.withLock {
                                    ensureCurrentRun()
                                    // A previously ready target may have lost its last owner while we hashed it.
                                    chapterOk = chapterOk && targetFile.isFile && targetFile.canRead() &&
                                        targetFile.length() > READY_FILE_MIN_BYTES
                                    dao.updateTrackDownloadState(track.id, chapterOk, if (chapterOk) targetFile.absolutePath else null)
                                    // #2062 — publish the committed local copy inside the
                                    // ownership transition so a concurrent removal cannot be
                                    // overtaken by a late hint. Reused/shared copies publish
                                    // through adoptSharedAudio's afterCommit for the same reason.
                                    if (chapterOk) {
                                        LocalCopyFreshness.record(bookId, track.id, targetFile.absolutePath)
                                    } else {
                                        LocalCopyFreshness.invalidate(bookId, track.id)
                                    }
                                }
                            }
                            if (chapterOk && !isReused && track != null) {
                                computedHash?.let { dao.updateTrackContentHash(track.id, it) }
                            }
                            // #392 — MB progress: sum actual file lengths for completed chapters
                            if (chapterOk) {
                                // #387: a refreshed URL can leave several old keys.
                                resumeFiles[chapter.id]?.forEach { partial ->
                                    partial.delete(::currentAttempt)
                                }
                                val bytesForChapter = try {
                                    when {
                                        targetFile.exists() && targetFile.length() > 0 -> targetFile.length()
                                        isReused || isShared -> {
                                            val path = track?.let {
                                                dao.getTrackLocalFilePath(bookId, it.id)
                                            } ?: targetFile.absolutePath
                                            try { File(path).length().takeIf { it > 0 } ?: 0L } catch (_: Exception) { 0L }
                                        }
                                        else -> 0L
                                    }
                                } catch (_: Exception) { 0L }
                                if (bytesForChapter > 0) downloadedBytes.addAndGet(bytesForChapter)
                            }
                            val ready = when {
                                isShared -> {
                                    sharedCount.incrementAndGet()
                                    readyCount.incrementAndGet()
                                }
                                isReused -> {
                                    reusedCount.incrementAndGet()
                                    readyCount.incrementAndGet()
                                }
                                chapterOk -> {
                                    successCount.incrementAndGet()
                                    readyCount.incrementAndGet()
                                }
                                else -> readyCount.get()
                            }
                            val currentProgress = ready.toFloat() / total
                            ensureCurrentRun()
                            if (!autoMode) {
                                _downloadBytesProgress.value = _downloadBytesProgress.value + (
                                    bookId to DownloadBytesProgress(
                                        completedChapters = ready,
                                        totalChapters = total,
                                        downloadedBytes = downloadedBytes.get(),
                                        totalBytes = estimatedTotalBytes,
                                        isApproximate = isApproximate
                                    )
                                    )
                                dao.updateDownloadStateWithState(
                                    bookId,
                                    isDownloaded = false,
                                    progress = currentProgress,
                                    state = DownloadState.DOWNLOADING
                                )
                            }
                        }
                    }
                }
                scheduled.awaitAll()
            }

            // Post-book hash dedup: after all chapters, ensure any remaining
            // hash matches across books are shared (covers the case where two
            // cards of same rendition have same content but different URLs and were
            // not caught per-chapter due to race). Re-check each track of this book.
            // This also handles the case where the book's chapters were already
            // downloaded but hashes now match a newer book's files.
            try {
                val myTracks = dao.getTracksForBookSync(bookId).filter { it.isDownloaded && it.contentHash != null }
                for (myTrack in myTracks) {
                    val hash = myTrack.contentHash ?: continue
                    val duplicate = dao.getTrackByContentHash(hash) ?: continue
                    if (duplicate.id == myTrack.id) continue
                    if (duplicate.localFilePath == null || duplicate.localFilePath == myTrack.localFilePath) continue
                    dao.adoptSharedAudio(
                        myTrack,
                        duplicate,
                        releasePrevious = true,
                        afterCommit = { path ->
                            LocalCopyFreshness.record(bookId, myTrack.id, path)
                        }
                    ) { ensureCurrentRun() }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("OfflineDownloads", "post-book hash dedup failed: ${e.message}")
            }

            val success = successCount.get()
            val shared = sharedCount.get()
            val reused = reusedCount.get()
            val totalSuccess = success + shared + reused
            // If some chapters were already downloaded before this run (target exists),
            // they were counted as success via the early `targetFile.exists()` path.
            // Those are part of `success` as well. For honest reporting, we consider
            // the book fully downloaded if totalSuccess == total.
            val allOk = totalSuccess == total
            val needsBrowserRefresh = browserRefreshRequired.get() == 1
            if (!autoMode) {
                if (needsBrowserRefresh) {
                    markPendingBrowserRefresh(
                        bookId = bookId,
                        failedChapterIds = browserFailedChapterIds,
                        pendingChapterIds = browserPendingChapterIds
                    )
                } else if (allOk) {
                    clearPendingBrowserRefresh(bookId)
                }
            }
            // But also need to consider already-existing files that were not counted
            // as success in this run? Actually they were counted as success (chapterOk true and successCount incremented).
            // So totalSuccess includes them.
            // #507 — a stale run (cancelled-then-restarted) must not
            // overwrite the restarted queue's terminal state.
            val downloaded = if (requestedChapterIds == null) totalSuccess else {
                val readyIds = dao.getTracksForBookSync(bookId).filter { it.isDownloaded }.map { it.id }.toSet()
                allChapters.count { it.track?.id in readyIds }
            }
            if (isCurrentGeneration(bookId, generation)) {
                if (autoMode) {
                    // Auto only owns the tracks it fetched; leave the manual
                    // queue's state field untouched while keeping the aggregate
                    // offline progress honest.
                    dao.updateDownloadState(
                        bookId,
                        isDownloaded = downloaded == allChapters.size,
                        progress = downloaded.toFloat() / allChapters.size
                    )
                } else {
                    dao.updateDownloadStateWithState(
                        bookId,
                        isDownloaded = downloaded == allChapters.size,
                        progress = downloaded.toFloat() / allChapters.size,
                        state = if (needsBrowserRefresh) DownloadState.PAUSED else DownloadState.IDLE
                    )
                    // #392 — clear bytes progress for this book after finish
                    _downloadBytesProgress.value = _downloadBytesProgress.value - bookId
                }
            }
            // A stale generation writes nothing — a restarted queue owns the
            // terminal state. (Deliberately silent: this path runs in
            // cancellation flows exercised by pure-JVM tests.)
            // #530 AC4 — the Source's own availability history: a run that
            // landed at least one chapter is a real success for that source.
            if (success > 0) {
                runCatching { sourceCooldown?.recordSuccess(sourceId, nowMillis()) }
            }
            return OfflineDownloadResult(
                downloadedChapters = success,
                totalChapters = total,
                sharedChapters = shared,
                reusedChapters = reused,
                requiresBrowserRefresh = needsBrowserRefresh
            )
        } catch (e: CancellationException) {
            // #507 — a cancelled queue must never strand the Edition in
            // DOWNLOADING (the pre-fix stuck-queue bug: awaitAll threw past
            // the terminal write). Completed files stay; the state is PAUSED
            // with honest progress so the next run resumes the missing
            // chapters. A stale generation writes nothing — a restarted
            // queue owns the terminal state.
            if (!autoMode && isCurrentGeneration(bookId, generation)) {
                dao.updateDownloadStateWithState(
                    bookId,
                    isDownloaded = false,
                    progress = readyCount.get().toFloat() / total,
                    state = DownloadState.PAUSED
                )
                _downloadBytesProgress.value = _downloadBytesProgress.value - bookId
            }
            throw e
        }
    }

    // =====================================================================
    // #394 — Pause / Continue / Cancel download controls
    // =====================================================================

    /**
     * #394 — Pause an active download. Cancels the coroutine, keeps completed
     * tracks' localFilePath + contentHash, deletes only `*.tmp` files of
     * in-progress chapters, and sets downloadState = PAUSED.
     *
     * The PAUSED state is persisted in Room (`library_entries.downloadState`)
     * so it survives process death and app restart.
     */
    suspend fun pauseDownload(bookId: String) {
        // #507 — invalidate any in-flight loop tail before touching state.
        // The dying loop's own finally stays current (no restart raced it),
        // so it still writes its honest PAUSED; the explicit write below
        // re-affirms only while no newer queue took over meanwhile.
        val generation = nextGeneration(bookId)
        val autoJob = cancelAutoDownloadForBook(bookId)
        val job = _activeDownloadJobs.value[bookId]
        if (job != null && job.isActive) {
            // Cancel the active download coroutine.
            job.cancel()
            // Bounded wait: a worker parked in a blocking socket read lands
            // on the read timeout; the UI must unblock regardless. A zombie
            // tail that finishes later hits the generation guard above.
            try {
                kotlinx.coroutines.withTimeoutOrNull(5_000) { job.join() }
            } catch (_: Exception) {}
            unregisterDownloadJob(bookId, job)
        }
        if (autoJob != null) {
            try {
                kotlinx.coroutines.withTimeoutOrNull(5_000) { autoJob.join() }
            } catch (_: Exception) {}
        }

        // Clean up temp files of in-progress chapters (always, even without
        // an active job — a previous crash may have left tmp files behind).
        deleteTemporaryFilesForBook(bookId, generation)

        // Set PAUSED state — completed tracks keep their localFilePath + contentHash.
        // Only while no restarted queue took over during the join above.
        val current = dao.getAudiobookById(bookId)
        val progress = current?.downloadProgress ?: 0f
        if (isCurrentGeneration(bookId, generation) &&
            (progress > 0f || current?.downloadState == DownloadState.DOWNLOADING)
        ) {
            dao.updateDownloadStateWithState(bookId, false, progress, DownloadState.PAUSED)
        }
        if (isCurrentGeneration(bookId, generation)) {
            _downloadBytesProgress.value = _downloadBytesProgress.value - bookId
        }
    }

    /**
     * #394 — Continue a paused download. Resumes only chapters that are not
     * yet downloaded (localFilePath is null or isDownloaded is false), preserving
     * URL/hash dedup for already-completed chapters.
     *
     * No-op if the download is not in PAUSED state.
     */
    suspend fun continueDownload(bookId: String): OfflineDownloadResult {
        val entry = dao.getAudiobookById(bookId) ?: return OfflineDownloadResult(0, 0)
        if (entry.downloadState != DownloadState.PAUSED) return OfflineDownloadResult(0, 0)
        cancelAutoDownload()
        // Resume the download — downloadAudiobookOffline already skips chapters
        // whose targetFile exists and is valid (>100 bytes), so calling it again
        // effectively downloads only the missing chapters.
        return downloadAudiobookOffline(bookId)
    }

    /**
     * #394 — Cancel a download, keeping completed files for resume (#507).
     * Completed tracks keep their localFilePath + contentHash, only `*.tmp`
     * files of in-progress chapters are deleted. The state becomes PAUSED
     * (resumable via [continueDownload]) instead of stranding DOWNLOADING;
     * explicit deletion stays behind [removeOfflineDownload]. A cancel is
     * never a network error and never requests browser recovery.
     *
     * Also cancels any active download coroutine.
     */
    suspend fun cancelDownload(bookId: String) {
        // #507 — invalidate the dying loop's tail before touching state. Its
        // own finally stays current (unless a restart raced us) and writes
        // its honest PAUSED; the explicit write below re-affirms only while
        // this cancel is still the newest intent.
        val generation = nextGeneration(bookId)
        // Cancel active download if any (bounded wait — see pauseDownload).
        val autoJob = cancelAutoDownloadForBook(bookId)
        val job = _activeDownloadJobs.value[bookId]
        if (job != null && job.isActive) {
            job.cancel()
            try {
                kotlinx.coroutines.withTimeoutOrNull(5_000) { job.join() }
            } catch (_: Exception) {}
        }
        if (job != null) unregisterDownloadJob(bookId, job)
        if (autoJob != null) {
            try {
                kotlinx.coroutines.withTimeoutOrNull(5_000) { autoJob.join() }
            } catch (_: Exception) {}
        }

        // Delete only temp files of in-progress chapters; completed copies
        // stay so the next run downloads just the missing chapters.
        deleteTemporaryFilesForBook(bookId, generation)
        // Keep honest progress; PAUSED resumes, IDLE restarts cleanly —
        // and only while no restarted queue took over during the join.
        val current = dao.getAudiobookById(bookId)
        // The aggregate Library Entry can lag behind track writes when Cancel
        // races the queue. Physical ready tracks are the authoritative source
        // for resumability, so never collapse a partial download back to IDLE.
        val tracks = dao.getTracksForBookSync(bookId)
        val chapters = dao.getChaptersListForBook(bookId)
        val trackIndexes = tracks.map { it.trackIndex }.toSet()
        val readyTrackIndexes = tracks.asSequence()
            .filter { track ->
                track.localFilePath?.let { path ->
                    val file = File(path)
                    file.exists() && file.length() > 100L
                } == true
            }
            .map { it.trackIndex }
            .toSet()
        // A cancelled generation may stop after counting existing chapter
        // files but before healing their SourceTrack rows. The validated file
        // is still playable and must keep the download resumable.
        val readyFileCount = resolveBaseDir()?.let { baseDir ->
            val audioDir = File(baseDir, OFFLINE_AUDIO_DIR)
            val currentFileNames = chapters.mapTo(mutableSetOf()) { "${it.id}.mp3" }
            val legacyBookPrefix = "${bookId}_ch_"
            audioDir.listFiles()?.asSequence()
                ?.filter { file ->
                    file.isFile && file.length() > 100L && file.name.endsWith(".mp3") &&
                        (file.name in currentFileNames || file.name.startsWith(legacyBookPrefix))
                }
                ?.map { it.name }
                ?.distinct()
                ?.count()
                ?: 0
        } ?: 0
        val chapterIndexes = chapters.map { it.chapterIndex }.toSet()
        val totalIndexes = chapterIndexes.ifEmpty { trackIndexes }
        val readyTrackCount = readyTrackIndexes.count { it in totalIndexes }
        // These two views normally describe the same files. Taking the larger
        // count heals either stale Room rows or a migrated filename without
        // double-counting the chapter.
        val readyCountFromStorage = maxOf(readyTrackCount, readyFileCount)
            .coerceAtMost(totalIndexes.size)
        val trackProgress = if (totalIndexes.isEmpty()) {
            0f
        } else {
            readyCountFromStorage.toFloat() / totalIndexes.size
        }
        val progress = maxOf(current?.downloadProgress ?: 0f, trackProgress)
        if (isCurrentGeneration(bookId, generation)) {
            dao.updateDownloadStateWithState(
                bookId,
                isDownloaded = false,
                progress = progress,
                state = if (readyCountFromStorage > 0 || progress > 0f ||
                    current?.downloadState == DownloadState.DOWNLOADING
                ) {
                    DownloadState.PAUSED
                } else {
                    DownloadState.IDLE
                }
            )
            _downloadBytesProgress.value = _downloadBytesProgress.value - bookId
        }
    }

    /** Delete interrupted chapter copies for one book without touching other queues. */
    /**
     * #387 — keeps a partial chapter download for the next run: the run's
     * session temp becomes the stable resume temp (keyed by chapter AND
     * track url, never `*.tmp` so pause/cancel cleanup keeps its contract).
     * No-op when there is nothing worth keeping; never throws — a stash
     * must never fail a chapter. On rename failure the temp is deleted
     * (an orphan session temp is today's behavior, not a new leak: the
     * next run's cleanup removes it).
     */
    private fun stashResumeTemp(tempFile: File, chapterId: String, trackUrl: String?, etag: String?) {
        try {
            if (trackUrl.isNullOrBlank()) {
                try { tempFile.delete() } catch (_: Exception) {}
                return
            }
            if (!tempFile.exists() || tempFile.length() <= 0) return
            val resumeTemp = File(tempFile.parentFile, DownloadResumePolicy.resumeTempName(chapterId, trackUrl))
            val validatorFile = File(resumeTemp.path + ".etag")
            val validator = DownloadResumePolicy.strongEtag(etag)
                ?.encodeToByteArray()?.takeIf { it.size <= MAX_VALIDATOR_BYTES }
            if (validator == null) {
                tempFile.delete()
                return
            }
            if (tempFile.absolutePath == resumeTemp.absolutePath) return
            synchronized(resumeLock) {
                // A late cancellation must never overwrite another attempt's stash.
                if (resumeTemp.exists()) {
                    tempFile.delete()
                    return
                }
                resumeOwners.remove(resumeTemp)
                if ((validatorFile.exists() && !validatorFile.delete()) || !tempFile.renameTo(resumeTemp)) {
                    tempFile.delete()
                    return
                }
                try {
                    validatorFile.writeBytes(validator)
                } catch (_: Exception) {
                    resumeTemp.delete()
                    validatorFile.delete()
                }
            }
        } catch (_: Exception) {
            try { tempFile.delete() } catch (_: Exception) {}
        }
    }

    // Only the queue start needs the index. Pause and cancel just remove old session temps.
    private suspend fun deleteTemporaryFilesForBook(
        bookId: String,
        beforeGeneration: Long,
        collectResumeFiles: Boolean = false,
    ): Map<String, List<ResumePartial>> {
        val chapterIds = dao.getChaptersListForBook(bookId).mapTo(mutableSetOf()) { it.id }
        if (chapterIds.isEmpty()) return emptyMap()
        val baseDir = resolveBaseDir() ?: return emptyMap()
        val audioDir = File(baseDir, OFFLINE_AUDIO_DIR)
        return scanDownloadFiles(audioDir, chapterIds, downloadSessionId, beforeGeneration, collectResumeFiles) {
            isCurrentGeneration(bookId, beforeGeneration)
        }
    }

    /**
     * Whether a download is currently active (not paused, not idle) for the
     * given bookId. The notification service uses this to decide which
     * buttons to show.
     */
    fun isDownloading(bookId: String): Boolean {
        val job = _activeDownloadJobs.value[bookId]
        if (job != null && job.isActive) return true
        return synchronized(autoDownloadLock) {
            val auto = activeAutoDownload
            auto != null && auto.bookId == bookId && auto.job.isActive
        }
    }

    /** One download at a time is the UI contract; notification actions honour it too. */
    fun hasActiveDownload(): Boolean =
        hasActiveManualJob() || synchronized(autoDownloadLock) {
            activeAutoDownload?.job?.isActive == true
        }

    /** Whether a user-started queue is active (auto work is separate). */
    fun hasActiveManualDownload(): Boolean = hasActiveManualJob()

    /**
     * Whether a download is paused for the given bookId.
     */
    suspend fun isPaused(bookId: String): Boolean {
        val entry = dao.getAudiobookById(bookId)
        return entry?.downloadState == DownloadState.PAUSED
    }

    /** #2062 — every `type = "local"` source of the book is the listener's own audio, never a download. */
    private suspend fun localSourceIds(bookId: String): Set<String> =
        dao.getSourcesForBookSync(bookId)
            .filter { it.type == LOCAL_SOURCE_TYPE }
            .mapTo(mutableSetOf()) { it.id }

    private suspend fun removeTrackCopy(bookId: String, track: SourceTrackEntity) = sharedAudioOwnership.withLock {
        val current = dao.getTrackById(track.id) ?: return@withLock
        if (current.sourceId != track.sourceId) return@withLock
        // #2062 — download removal must not clear a local import's flag, path
        // or exact content hash; that copy is the listener's only audio and
        // its hash is what exact-hash access recovery relies on.
        if (current.sourceId in localSourceIds(bookId)) return@withLock
        val path = current.localFilePath
        // A failed lookup must leave both the file and its owner intact.
        val lastCopy = path != null && dao.getTracksByFilePath(path).none { it.id != track.id }
        dao.updateTrackDownloadState(track.id, isDownloaded = false, filePath = null)
        LocalCopyFreshness.invalidate(bookId, track.id)
        if (lastCopy) File(path).delete()
    }

    suspend fun removeOfflineDownload(bookId: String) {
        tryRemoveOfflineDownload(bookId)
    }

    internal suspend fun tryRemoveOfflineDownload(bookId: String): Boolean {
        synchronized(writers) {
            if (bookId in writers || isDownloading(bookId) || !removing.add(bookId)) return false
        }
        try {
            deleteOfflineFiles(bookId)
            return true
        } finally {
            synchronized(writers) { removing.remove(bookId) }
        }
    }

    private suspend fun deleteOfflineFiles(bookId: String) {
        // ADR-0007: the physical copies live on the TRACK rows.
        val tracks = dao.getTracksForBookSync(bookId)
        val localIds = localSourceIds(bookId)
        val remoteTracks = tracks.filter { it.sourceId !in localIds }
        remoteTracks.forEach { track ->
            removeTrackCopy(bookId, track)
        }
        // The copies are gone; the hashes must not pretend they still exist,
        // otherwise a later re-import of the same files would be skipped as
        // "duplicate" and the book would stay unplayable (wayfinder #48+#50).
        // #2062 — the DAO query excludes `type = "local"` tracks: their exact
        // hash is the identity proof for local-access recovery.
        dao.clearTrackContentHashesForBook(bookId)
        // #899 — the destructive action must leave NO file behind. A kept
        // Range-resume partial (#387) is keyed by chapter + track url and is
        // referenced by no track row, so the reference-counted sweep above
        // never sees it; without this, «Видалити файли» would contradict its
        // own confirmation and the manager's «зайнято» figure would keep
        // counting hidden bytes.
        deleteScratchFilesForBook(bookId)
        // #394: use updateDownloadStateWithState to also reset downloadState
        // to IDLE. Without this, a PAUSED download that gets its files
        // removed would stay stuck in PAUSED state with no files on disk.
        // #2062 — a local-only book is not this action's business and keeps
        // its "on device" state; a mixed Work resets only the download half.
        if (remoteTracks.isNotEmpty()) {
            dao.updateDownloadStateWithState(bookId, isDownloaded = false, progress = 0f, state = DownloadState.IDLE)
        }
    }

    /**
     * #899 — deletes the book's scratch files: the stable Range-resume
     * partials (`<chapterId>.<urlKey>.mp3.resume`, #387) and any stale session
     * `*.tmp`. This is the DESTRUCTIVE path — unlike
     * [deleteTemporaryFilesForBook], which pause and cancel use and which must
     * KEEP the resume partials, the offline copy is already gone here, so its
     * scratch has nothing left to resume.
     */
    private suspend fun deleteScratchFilesForBook(bookId: String) {
        val chapterIds = dao.getChaptersListForBook(bookId).mapTo(mutableSetOf()) { it.id }
        if (chapterIds.isEmpty()) return
        val baseDir = resolveBaseDir() ?: return
        val audioDir = File(baseDir, OFFLINE_AUDIO_DIR)
        val seen = mutableSetOf<String>()
        val names = try { audioDir.list() } catch (_: SecurityException) { null } ?: return
        for (name in names) {
            currentCoroutineContext().ensureActive()
            try {
                if (name.endsWith(".tmp")) {
                    val chapterId = tempChapterId(name) ?: continue
                    if (chapterId in chapterIds) {
                        synchronized(resumeLock) { File(audioDir, name).takeIf { it.isFile }?.delete() }
                    }
                    continue
                }
                val partialName = name.removeSuffix(".etag")
                val chapterId = resumeChapterId(partialName) ?: continue
                if (chapterId !in chapterIds || !seen.add(partialName)) continue
                // Delete each pair once. A later stash must not lose its validator
                // when the second directory entry from this snapshot comes up.
                synchronized(resumeLock) {
                    val file = File(audioDir, partialName)
                    resumeOwners.remove(file)
                    if (file.isFile) file.delete()
                    val validator = File(audioDir, "$partialName.etag")
                    if (validator.isFile) validator.delete()
                }
            } catch (_: SecurityException) {
                // Best effort, as for completed tracks.
            }
        }
    }

    /**
     * #397 — removes the offline copy of ONE chapter (its Source Tracks) and
     * keeps the rest. Reference-counted like [removeOfflineDownload]: a file
     * shared with another downloaded track is not deleted. The book-level
     * `isDownloaded` becomes true only when every track is still on disk, so
     * a partial removal leaves an honest «Офлайн (N/M)» state.
     */
    suspend fun removeChapterDownload(bookId: String, chapterIndex: Int) {
        val localIds = localSourceIds(bookId)
        val tracks = dao.getTracksForBookSync(bookId)
            .filter { it.trackIndex == chapterIndex && it.isDownloaded && it.sourceId !in localIds }
        for (track in tracks) {
            removeTrackCopy(bookId, track)
            dao.updateTrackContentHash(track.id, null)
        }
        recomputeBookDownloadState(bookId)
    }

    private suspend fun recomputeBookDownloadState(bookId: String) {
        val tracks = dao.getTracksForBookSync(bookId)
        val total = tracks.size
        val downloaded = tracks.count { it.isDownloaded }
        val all = total > 0 && downloaded == total
        dao.updateDownloadStateWithState(
            bookId,
            isDownloaded = all,
            progress = if (all) 1f else 0f,
            state = DownloadState.IDLE
        )
    }

    /** #1163 — the SOURCE downloads, summed over the actual files on disk. */
    fun getAudioCacheSizeBytes(): Long {
        val baseDir = resolveBaseDir() ?: return 0L
        // Phase 2.5 hotfix (HI-002 / PERF-015): previously read
        // filesDir/audio_downloads while downloadAudiobookOffline wrote
        // filesDir/audiobooks. Cache size was always 0 MB.
        return directorySizeBytes(File(baseDir, OFFLINE_AUDIO_DIR))
    }

    /**
     * #1163 — the private copies of local imports (`filesDir/local_imports`),
     * summed over the actual files on disk.
     *
     * The directory NAME is read from [LibraryImport.LOCAL_AUDIO_DIR] and never
     * written down again: the import owns where a copy lives, this module only
     * accounts for it. The staging dir is deliberately NOT counted — it holds
     * no committed copy, so its bytes would be a promise about a file that does
     * not exist yet.
     */
    fun getLocalCopiesSizeBytes(): Long {
        val baseDir = resolveBaseDir() ?: return 0L
        return directorySizeBytes(File(baseDir, LibraryImport.LOCAL_AUDIO_DIR))
    }

    /**
     * #1163 — what the APP itself occupies, split by the two things that are
     * app data: the Source downloads ([getAudioCacheSizeBytes]) and the private
     * copies of local imports ([getLocalCopiesSizeBytes]).
     *
     * Both numbers are sums of ACTUAL file lengths, never an estimate from
     * chapter durations. A file the listener keeps in an external folder is not
     * app data and is deliberately in neither — the storage screen must not
     * rename someone else's folder as the app's bytes.
     */
    fun getAppStorageUsage(): AppStorageUsage = AppStorageUsage(
        downloadedBytes = getAudioCacheSizeBytes(),
        localCopyBytes = getLocalCopiesSizeBytes()
    )

    private fun directorySizeBytes(dir: File): Long {
        if (!dir.exists()) return 0L
        var total = 0L
        dir.walkTopDown().forEach { file ->
            if (file.isFile) total += file.length()
        }
        return total
    }

    /**
     * #1163 — the books whose audio really IS on this device: at least one of
     * their Sources is readable IN FULL — every one of that Source's tracks
     * points at an existing, non-empty file.
     *
     * Whole-Source completeness, not "some track somewhere": the chip this feeds
     * is «На пристрої», and a book with 3 of 20 chapters is not a book you have
     * (the partial case keeps its honest «Офлайн (N/M)» badge instead). The rule
     * is the repository's existing one for a downloaded book — see
     * `DownloadedBookProof` — with the local import included, because its
     * private copy is the only copy it has (ADR-0057).
     *
     * Availability is read off the FILESYSTEM, not off the historical
     * `isDownloaded` flag: that flag survives a cleared directory, a lost copy
     * and a hand-deleted file, and while it stands this filter promises audio
     * that cannot be played. A file the listener keeps in an external folder is
     * not an app copy: until the by-reference read (#1185) lands, it is not
     * claimed here.
     */
    suspend fun bookIdsOnDevice(): Set<String> = withContext(Dispatchers.IO) {
        // Bound path lifetime to one book even when the entire library is offline.
        dao.bookIdsWithLocalPaths().filterTo(mutableSetOf()) { bookId ->
            dao.trackPathsForBook(bookId)
                .groupBy { it.sourceId }
                .values
                .any { sourceTracks ->
                    sourceTracks.all { track ->
                        track.localFilePath?.let { path ->
                            val file = File(path)
                            file.isFile && file.length() > 0L
                        } == true
                    }
                }
        }
    }

    /**
     * #1163 — «Очистити завантаження» destroys the SOURCE downloads and the
     * state that says they were here. It is not the local import's action and
     * no longer pretends to be one.
     *
     * The old body deleted `filesDir/audiobooks` and then reset EVERY book and
     * EVERY track through the DAO's global `markAllNotDownloaded()` +
     * `clearAllTracksDownloadState()` pair. A local import's copy is not a
     * download: it is the only copy of a book the listener brought into the
     * library (ADR-0057 — losing the original never deletes it), yet that pair
     * wiped its `localFilePath` and its `isDownloaded` flag. The book kept its
     * gigabytes on disk and lost its «on device» state — the two halves of
     * #1163. Both global queries are gone with this change; the scoped reset
     * below replaced them.
     *
     * The reset is therefore scoped per book, by the source its tracks belong
     * to: a `type = "local"` source is the listener's own copy and is left
     * completely alone — file path, download flag and download state. A book
     * that also carries source tracks (a merged local import) is reset like any
     * other download, because those tracks really were downloads.
     */
    suspend fun clearAllAudioCache() {
        cancelAutoDownload()
        val baseDir = resolveBaseDir()
        withContext(Dispatchers.IO) {
            sharedAudioOwnership.withLock {
                if (baseDir != null) {
                    // Phase 2.5 hotfix (HI-002 / PERF-015): same constant as
                    // getAudioCacheSizeBytes and downloadAudiobookOffline.
                    val audioDir = File(baseDir, OFFLINE_AUDIO_DIR)
                    if (audioDir.exists()) {
                        audioDir.deleteRecursively()
                    }
                }
                for (book in dao.getAllAudiobooksOnce()) {
                    val localSourceIds = dao.getSourcesForBookSync(book.id)
                        .filter { it.type == LOCAL_SOURCE_TYPE }
                        .map { it.id }
                        .toSet()
                    val tracks = dao.getTracksForBookSync(book.id)
                    for (track in tracks) {
                        // A local copy is not a download: it keeps its path and its
                        // state even when it shares the book with source tracks.
                        if (track.sourceId in localSourceIds) continue
                        dao.updateTrackDownloadState(track.id, isDownloaded = false, filePath = null)
                        LocalCopyFreshness.invalidate(book.id, track.id)
                    }
                    // A LOCAL-ONLY book is not this action's business at all. Every
                    // other book is reset — including one whose download flag was
                    // set before its track rows existed (the pre-#1163 shape).
                    val localOnly = localSourceIds.isNotEmpty() &&
                        tracks.none { it.sourceId !in localSourceIds }
                    if (!localOnly) {
                        dao.updateDownloadStateWithState(
                            book.id,
                            isDownloaded = false,
                            progress = 0f,
                            state = DownloadState.IDLE
                        )
                    }
                }
            }
        }
    }

    companion object {
        /** Single source of truth for the offline-audio directory name. */
        const val OFFLINE_AUDIO_DIR = "audiobooks"

        /**
         * #1163 — the source type a local import writes for its private copy
         * (see `LibraryImport`). A track of such a source is the listener's own
         * file, never a download.
         */
        private const val LOCAL_SOURCE_TYPE = "local"

        /** #531 — a file at least this big is a READY chapter, never a stub. */
        private const val READY_FILE_MIN_BYTES = 100L
    }
}

/**
 * #1163 — what the app itself occupies on the device, split by the two things
 * that are app data: the Source downloads and the private copies of local
 * imports. Both are measured from the actual files, so the pair answers «куди
 * поділися 3,23 ГБ» with the app's own bytes instead of one folder's.
 */
data class AppStorageUsage(val downloadedBytes: Long, val localCopyBytes: Long) {
    val totalBytes: Long get() = downloadedBytes + localCopyBytes
}

// Chapter IDs may contain dots. Strip only the final URL key or temp suffix.
private fun resumeChapterId(partialName: String): String? {
    if (!partialName.endsWith(".mp3.resume")) return null
    val stem = partialName.removeSuffix(".mp3.resume")
    val key = stem.substringAfterLast('.', "")
    if (key.length != 16 || !key.all { it in '0'..'9' || it in 'a'..'f' }) return null
    return stem.substringBeforeLast('.', "")
}

private fun tempChapterId(name: String): String? {
    if (name.endsWith(".mp3.tmp")) return name.removeSuffix(".mp3.tmp")
    val suffix = name.substringAfterLast(".mp3.", "").removeSuffix(".tmp")
    val session = suffix.substringBeforeLast('.', "")
    if ('.' in session || suffix.startsWith('.') || suffix.substringAfterLast('.').toLongOrNull() == null) return null
    return name.substringBeforeLast(".mp3.", "")
}

// Build once before launching the chapter jobs. Their reads cannot pick up new
// partials stashed by a failed or cancelled sibling during this run.
private fun scanDownloadFiles(
    audioDir: File,
    chapterIds: Set<String>,
    downloadSessionId: String,
    beforeGeneration: Long,
    collectResumeFiles: Boolean,
    current: () -> Boolean,
): Map<String, List<ResumePartial>> {
    val resumeFiles = mutableMapOf<String, MutableList<ResumePartial>>()
    audioDir.list()?.forEach { name ->
        if (collectResumeFiles) {
            val partialName = name.removeSuffix(".etag")
            val chapterId = resumeChapterId(partialName)
            if (chapterId != null && chapterId in chapterIds) {
                val file = File(audioDir, partialName)
                synchronized(resumeLock) {
                    // Index the pair once, including orphan validators left by a crash.
                    if (current() && (if (name == partialName) file.isFile else !file.exists())) {
                        resumeFiles.getOrPut(chapterId) { mutableListOf() }.add(ResumePartial(file))
                    }
                }
            }
        }
        if (!name.endsWith(".tmp")) return@forEach
        val legacy = name.endsWith(".mp3.tmp")
        val chapterId = tempChapterId(name) ?: return@forEach
        if (chapterId !in chapterIds) return@forEach
        val ownership = name.substringAfterLast(".mp3.", "").removeSuffix(".tmp").split('.')
        val owner = ownership.lastOrNull()?.toLongOrNull()
        val sameSession = ownership.size == 2 && ownership.first() == downloadSessionId
        if (legacy || !sameSession || (owner != null && owner < beforeGeneration)) {
            try { File(audioDir, name).delete() } catch (_: Exception) {}
        }
    }
    return resumeFiles
}

// A name can be reused even with identical size and timestamp. Only the latest
// snapshot may consume it. Weak keys let abandoned queues release their entries.
private const val MAX_VALIDATOR_BYTES = 8192
private val resumeLock = Any()
private val resumeOwners = java.util.WeakHashMap<File, Any>()

// A writer outside resumeLock can preserve both length and mtime. Compare
// bounded bytes, not a whole audiobook. An unreadable pair is never consumed.
private fun resumeSample(file: File, validator: Boolean): ByteArray? {
    return try {
        if (!file.exists()) return byteArrayOf()
        if (!file.isFile) return null
        java.io.RandomAccessFile(file, "r").use { input ->
            val length = input.length()
            // Older versions could stash oversized tags. Sample those for cleanup only.
            val count = if (validator && length <= MAX_VALIDATOR_BYTES) length.toInt() else minOf(length, 512L).toInt()
            val bytes = ByteArray(count)
            if (length == count.toLong()) {
                input.readFully(bytes)
            } else {
                input.readFully(bytes, 0, 256)
                input.seek(length - 256)
                input.readFully(bytes, 256, 256)
            }
            bytes
        }
    } catch (_: java.io.IOException) {
        null
    } catch (_: SecurityException) {
        null
    }
}

private class ResumePartial(val file: File) {
    private val validator = File(file.path + ".etag")
    private val hasData = file.isFile
    private val hasValidator = validator.isFile
    private val dataSample = resumeSample(file, validator = false)
    private val tagBytes = resumeSample(validator, validator = true)
    private val tagSize = validator.length()
    private val tagModified = validator.lastModified()
    private val size = file.length()
    private val modified = file.lastModified()
    private val token = Any()

    init {
        // Replace the weak key itself, not just its value.
        resumeOwners.remove(file)
        resumeOwners[file] = token
    }

    private fun unchanged() = resumeOwners[file] === token && file.isFile == hasData &&
        file.length() == size && file.lastModified() == modified &&
        validator.isFile == hasValidator && validator.length() == tagSize && validator.lastModified() == tagModified &&
        dataSample != null && dataSample.contentEquals(resumeSample(file, validator = false)) &&
        tagBytes != null && tagBytes.contentEquals(resumeSample(validator, validator = true))

    fun adopt(temp: File, current: () -> Boolean): Pair<Long, String>? = synchronized(resumeLock) {
        if (!current() || !unchanged()) return null
        val tag = if (tagSize <= MAX_VALIDATOR_BYTES) DownloadResumePolicy.strongEtag(tagBytes?.decodeToString()) else null
        resumeOwners.remove(file)
        if (!hasData || size == 0L || tag == null) {
            if (hasData) file.delete()
            validator.delete()
            return null
        }
        if (!file.renameTo(temp)) return null
        validator.delete()
        size to tag
    }

    fun delete(current: () -> Boolean) = synchronized(resumeLock) {
        try {
            if (unchanged() && current()) {
                resumeOwners.remove(file)
                if (hasData) file.delete()
                validator.delete()
            }
        } catch (_: SecurityException) {
            // Best-effort cleanup must not fail a completed chapter.
        }
    }
}
