@file:androidx.annotation.OptIn(UnstableApi::class)

package com.slukhayka.audiobooks.player

import android.content.ComponentName
import android.content.Context
import android.net.Uri
import com.slukhayka.audiobooks.data.duration.ChapterDurationConsensus
import com.slukhayka.audiobooks.data.duration.StreamSizeDurationCheck
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import android.os.Build
import android.util.Log
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import com.slukhayka.audiobooks.data.privacy.TransportClients
import com.slukhayka.audiobooks.data.privacy.AudioNoticePolicy
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.slukhayka.audiobooks.R
import com.slukhayka.audiobooks.data.catalog.SourceCatalog
import com.slukhayka.audiobooks.data.catalog.PlaybackFallbackResolver
import com.slukhayka.audiobooks.data.db.AudiobookEntity
import com.slukhayka.audiobooks.data.db.BookmarkEntity
import com.slukhayka.audiobooks.data.db.ChapterEntity
import com.slukhayka.audiobooks.data.db.PlaybackEventFilter
import com.slukhayka.audiobooks.data.db.PlaybackEventKind
import com.slukhayka.audiobooks.data.db.PlaybackEventPolicy
import com.slukhayka.audiobooks.data.db.SourceTrackEntity
import com.slukhayka.audiobooks.data.downloads.LocalCopyFreshness
import com.slukhayka.audiobooks.data.listening.ListeningObservation
import com.slukhayka.audiobooks.data.listening.ListeningStateStore
import com.slukhayka.audiobooks.data.listening.ProgressSyncController
import com.slukhayka.audiobooks.data.listening.startsAtBookEnd
import com.slukhayka.audiobooks.data.source.YouTubeTracks
import com.slukhayka.audiobooks.data.source.headersFor
import com.slukhayka.audiobooks.data.source.sourceIdForUrl
import com.slukhayka.audiobooks.widget.WidgetSnapshotSampler
import com.slukhayka.audiobooks.widget.WidgetStateMapper
import com.slukhayka.audiobooks.widget.publishWidgetSnapshot
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect

/** One-shot user feedback emitted only at sleep-timer transitions. */
sealed interface SleepTimerNotice {
    data object FadeWarning : SleepTimerNotice
    data class Extended(val remainingSeconds: Int) : SleepTimerNotice
}

/**
 * Issue #381 (a11y/UX-аудит v1.3.6): typed category of the failure carried
 * next to [PlayerState.lastErrorMsg]. The UI used to substring-match the
 * human text («недоступна») to decide whether a detail line may render — a
 * fragile coupling that breaks the moment the wording changes or a non-
 * Ukrainian string slips in; technical codes and hosts stay in the failure
 * ledger and event log rather than leaking into listener-facing copy.
 * The manager classifies every failure itself:
 * - [TRANSIENT] — recoverable in principle (stream error, 45 s prepare
 *   timeout, generic prepare exceptions): the detail text is shown as-is;
 * - [LOCAL_ACCESS] — a local import's SAF document is truly unreadable:
 *   the player shows the shared access-recovery actions first, never a retry
 *   loop on the dead `content://` URI or an automatic narration switch;
 * - [UNAVAILABLE] — the permanent honest state (exhausted heal budget, no
 *   resolved chapters, failed YouTube resolution): title-only card.
 */
enum class PlaybackErrorKind {
    NONE,
    TRANSIENT,
    LOCAL_ACCESS,
    UNAVAILABLE
}

data class PlayerState(
    val currentBook: AudiobookEntity? = null,
    val chapters: List<ChapterEntity> = emptyList(),
    val currentChapterIndex: Int = 0,
    val isPlaying: Boolean = false,
    val currentPositionMs: Long = 0L,
    val durationMs: Long = 1000L,
    val playbackSpeed: Float = 1.0f,
    val audioEffects: EditionAudioEffects = EditionAudioEffects(),
    val appliedAudioEffects: AppliedAudioEffects = AppliedAudioEffects(),
    val sleepTimerMinutes: Int = 0,
    val sleepTimerRemainingSeconds: Int = 0,
    // Spec-22 T5: true while the timer is in «до кінця розділу» mode (-1).
    val isSleepTimerEndOfChapter: Boolean = false,
    val isBuffering: Boolean = false,
    val isOfflineMode: Boolean = false,
    val audioEngineMode: String = "4read Audio Engine",
    val currentStreamUrl: String = "",
    /** Physical Source used for the current chapter's headers/recovery. */
    val currentSourceId: String = "",
    val lastErrorMsg: String = "",
    // Issue #381: category of [lastErrorMsg]; reset together with it on every
    // new prepare so a stale UNAVAILABLE can never leak onto a retrying card.
    val errorKind: PlaybackErrorKind = PlaybackErrorKind.NONE,
    // Position-history undo (wayfinder #25): true while a big accidental seek
    // can be undone back to [undoFromPositionMs].
    val canUndoSeek: Boolean = false,
    val undoFromPositionMs: Long = 0L,
    /**
     * #1752 — why the last cast session handed playback back to the phone.
     * Separate from [lastErrorMsg] because [prepareChapter] clears that field
     * on every local prepare; this notice is written after the hand-back
     * prepare instead.
     */
    val castSessionOutcome: CastSessionOutcome? = null
)

/** A factual engine callback, used where optimistic transport state is unsafe. */
data class PlaybackStarted(
    val bookId: String,
    val chapterIndex: Int,
    val mediaUrl: String,
    val chapterId: String? = null,
    val sourceId: String = "",
    val providerId: String = "",
    val sourceUrl: String? = null,
    val load: Long = 0L,
    val catalogInstall: Any? = null
)

/**
 * Creates the [Player] that [AudioPlayerManager] drives.
 *
 * This exists purely as a test seam (GitHub issue #4): production builds a
 * real ExoPlayer inside [AudioPlayerManager] (wired to its own HTTP data
 * source factory so per-source headers can be set per book), while JVM unit
 * tests substitute `FakePlayerEngine` so they never touch ExoPlayer, the
 * network, or a real audio device.
 */
fun interface PlayerFactory {
    fun create(context: Context): Player
}

/**
 * AudioPlayerManager wraps Media3 ExoPlayer. This file opts into Media3's
 * `UnstableApi` surface (`@file:androidx.annotation.OptIn` — kotlin's
 * `@OptIn` is a no-op for androidx `@RequiresOptIn` markers) because we
 * intentionally call HttpDataSource.Factory accessors (`setUserAgent`,
 * `setDefaultRequestProperties`, etc.) that are not part of the stable API
 * yet.
 *
 * Historical note: before Phase 2.5 hotfix these calls were unguarded, which
 * caused `./gradlew lintDebug` to fail with 11 `UnsafeOptInUsageError`s and
 * was flagged as CRITICAL finding CR-004 in
 * docs/audits/2026-07-30-static-and-agents.md.
 *
 * Lifecycle change (background playback): the manager now owns ONE
 * long-lived [Player] for its whole lifetime instead of building a fresh
 * player per chapter. This is required for the MediaSession in
 * [PlaybackService] to keep working across chapter switches, and it avoids
 * paying the ExoPlayer construction cost on every chapter boundary.
 */
/**
 * ADR-0024 (#362): while a cast session is live, module-level commands route
 * to the remote engine through this hook at exactly ONE branch point per
 * public method — the engine boundary only. Everything above it (state
 * bookkeeping, listening events, smart rewind, progress persistence) stays
 * shared, so no second «cast logic» path can drift from the local one.
 */
internal interface CastEngineHook {
    val isActive: Boolean

    fun play()

    fun pause()

    fun stopAndClear()

    fun seekTo(positionMs: Long)

    fun prepareChapter(chapterIndex: Int, startPositionMs: Long, autoPlay: Boolean)

    fun setPlaybackSpeed(speed: Float)

    fun setVolume(volume: Float)
}

class AudioPlayerManager(
    private val context: Context,
    // ADR-0002: the player runs on the Listening State Store + the chapter-
    // fetch path, not the whole god module. All listening persistence funnels
    // through [ListeningStateStore]; chapter materialisation (incl. the 4read
    // page fallback) comes in as a suspend fetcher.
    private val listeningState: ListeningStateStore,
    // ADR-0007: the fetch path returns each logical chapter PAIRED with the
    // physical track of the book's primary source (playback resolves chapter
    // → track one-to-one by index: track.localFilePath ?: track.url).
    private val chapterFetcher: suspend (String) -> List<SourceCatalog.PlayableChapter>,
    /**
     * Spec-32 T4 (#234) — the self-healing seam: on a 404/403 stream failure
     * the manager re-resolves the source page through this lambda
     * (bookId, chapterIndex, failedUrl) -> freshUrl or null, and re-prepares
     * ONCE with the fresh URL ([StreamHealPolicy] decides; the budget is
     * one retry per user-initiated chapter prepare). Null in tests that
     * exercise the pre-heal behaviour.
     */
    private val streamUrlHealer: (suspend (String, Int, String) -> String?)? = null,
    /**
     * #504 — the playback-fallback seam: on a proven-remote 403/404 the
     * manager asks for the SAME chapter from a direct source of the SAME
     * narration ((book, chapterCount, chapterIndex, failedSourceId) ->
     * verified [PlaybackFallbackResolver.FallbackChapter] or null) and swaps
     * it in automatically, once per chapter prepare. Production wires the
     * sibling-edition resolver; null keeps the honest failure exactly as
     * before ([PlaybackFallbackPolicy] still decides).
     */
    private val chapterFallback: (suspend (
        AudiobookEntity,
        Int,
        Int,
        String?,
    ) -> PlaybackFallbackResolver.FallbackChapter?)? = null,
    private val injectedPlayerFactory: PlayerFactory? = null,
    /** Wall clock, injectable for deterministic smart-rewind tests. */
    private val now: () -> Long = System::currentTimeMillis,
    /** Global playback preferences; defaults to the real SharedPreferences store. */
    settings: PlaybackSettings? = null,
    /**
     * Dispatcher for the undo-candidate restore seeded on load (spec-16 T3,
     * flake #101). Tests inject the test scheduler so the restore lands
     * deterministically; production keeps the real IO pool. Other speculative
     * writes (event-log rows, bookmarks, progress) stay on Dispatchers.IO.
     */
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    /**
     * Spec-22 T4: whether the manager pushes sampled state to the home-screen
     * widget. Production keeps it on; tests disable it so a forever-running
     * widget collector cannot perturb the test scheduler.
     */
    private val widgetSyncEnabled: Boolean = true,
    /**
     * ADR-0051 (spec-43 T6) — Progress Sync: throttled upload at save points,
     * immediate on pauses/completions. Null in tests and without Firebase —
     * then nothing ever leaves the device.
     */
    private val progressSync: ProgressSyncController? = null,
    /**
     * Spec 2026-08-26 — the per-use stream resolution seam: a persisted track
     * URL that needs fresh resolution (YouTube watch URLs — the signed stream
     * URL expires and is never persisted) maps to a concrete playable URL
     * right before setMediaItem. Identity for plain URLs; null = honest
     * failure, no fabricated audio (ADR-0019).
     */
    private val streamUrlResolver: suspend (String) -> String? = { url -> url },
    /**
     * The 4read session cookie for stream headers, ALREADY resolved off the
     * main thread (production wires [StreamCookieCache.cachedHeader]).
     *
     * #1722 — this must stay a plain memory read: `CookieManager.getCookie`
     * is a synchronous Binder call, and every [prepareChapter] (play,
     * auto-advance) runs on the application looper.
     */
    private val cookieProvider: () -> String = { "" },
    /**
     * #1722 — refreshes [cookieProvider]'s value from the WebView jar. Always
     * invoked on [ioDispatcher], never on the main thread; null in tests that
     * only exercise the cached value.
     */
    private val refreshCookie: (suspend () -> Unit)? = null,
    /** Fresh metadata for a Play invalidated by confirmed topology replacement. */
    private val bookFetcher: (suspend (String) -> AudiobookEntity?)? = null,
    private val onBookCompleted: (String) -> Unit = {},
    /** Actual engine wall time; production persists outside the player session. */
    private val monotonicNow: () -> Long = android.os.SystemClock::elapsedRealtime,
    /**
     * #1173 (T9) — every real listening interval with the evidence observed
     * while it played, plus the honest end of a session. Null falls back to
     * writing the store directly (tests, and hosts without the app queue).
     */
    private val onListeningObservation: ((ListeningObservation) -> Unit)? = null,
    private val onActualPlaybackStarted: (Boolean) -> Unit = {},
    /**
     * #1173 (T9) — the moment the «до кінця розділу» mode was armed. Not the
     * TIMER_STOP event: at a chapter boundary the timer re-arms and that event
     * may never be written (#700).
     */
    private val onEndOfChapterArmed: () -> Unit = {},
    /**
     * #701 (US45) — «Відновлювач»: the self-heal really obtained a fresh URL
     * for the failed chapter and re-prepared with it.
     *
     * Called at the ONE point the heal turns into a remedy — after the fresh
     * URL passed the same-URL and blocked-audio refusals — because that is what
     * the mechanism's success IS: the page was re-read and a usable URL came
     * back. A heal that yields nothing reports the honest failure instead
     * ([reportHealFailed]) and never reaches this callback.
     *
     * The YouTube branch is deliberately NOT a caller: a watch URL never
     * changes, so that path only re-asks the resolver and cannot tell a rescue
     * from a second failure — recording it would record an attempt, not a
     * success (ADR-0014).
     */
    private val onStreamHealed: (() -> Unit)? = null,
    private val audioEffectsController: PlaybackAudioEffects = LocalPlaybackAudioEffects(),
    /**
     * #2062 — the off-main readability probe for a by-reference local SAF
     * document. Production reads the ContentResolver; tests inject a verdict.
     * Only a truly unreadable local import document becomes LOCAL_ACCESS.
     */
    private val localDocumentReadable: ((String) -> Boolean)? = null
) {

    private val _playerState = MutableStateFlow(PlayerState())
    val playerState: StateFlow<PlayerState> = _playerState.asStateFlow()

    /**
     * Session telemetry (wayfinder #52): ring buffer of recent events and
     * attempt/failure counters, surfaced in the diagnostic overlay
     * (PlayerDebugOverlay) and the exported journal. In-memory only; failures
     * additionally land in the durable Room ledger via
     * [com.slukhayka.audiobooks.data.listening.ListeningStateStore.recordPlaybackFailure].
     */
    val playbackEventLog = PlaybackEventLog()
    val playbackMetrics = PlaybackMetrics()

    /**
     * The single player instance, created on first playback (or first access
     * from [PlaybackService]) and reused for every chapter until [release].
     * The listener is attached exactly once.
     */
    private var mediaPlayer: Player? = null

    /**
     * Production HTTP data source factory, owned by the manager (spec-13 T2).
     * The playerjs CDN (`*.redirectto.cc`) is shared by audiobookmp3/sluhay/
     * sluhayknigi and 403s without the OWNING source's Referer, so the headers
     * must change per book — the manager sets them as default request
     * properties right before each chapter's prepare. A global hardcoded
     * Referer is impossible (and would leak a Referer onto hosts that need
     * none — SEC-004). Tests inject their own PlayerFactory and never touch
     * this one.
     *
     * #516 — the engine underneath is the shared privacy stack
     * ([TransportClients.playbackOkHttp]): app DNS / DoH, the chosen privacy
     * route, the shared browser identity and the bounded same-scheme-only
     * redirect rule ([PlaybackRedirects]). The former `DefaultHttpDataSource`
     * resolved names with the system resolver — under a broken system DNS
     * playback failed even while the app itself could resolve names. Range/
     * seek semantics ride OkHttp's standard streaming; per-chapter headers
     * keep the identical `setDefaultRequestProperties` contract.
     */
    private val httpDataSourceFactory = OkHttpDataSource.Factory(TransportClients.playbackCalls)
        .setUserAgent("Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36")
        // Device-session evidence (spec-13 S04 / spec-14 T6): log the HTTP
        // status and the per-source Referer actually applied for EVERY stream
        // request. This is what proves the redirectto.cc gate on the phone —
        // a 206 with `Referer=https://sluhay.com/` plays, a 403 without it
        // does not. onTransferStart fires right after open(), when the
        // response code is known; file:// (local) chapters never reach this
        // listener (it sits on the HTTP factory only).
        .setTransferListener(object : androidx.media3.datasource.TransferListener {
            override fun onTransferInitializing(
                source: androidx.media3.datasource.DataSource,
                dataSpec: androidx.media3.datasource.DataSpec,
                isReadingFromCache: Boolean
            ) = Unit

            override fun onTransferStart(
                source: androidx.media3.datasource.DataSource,
                dataSpec: androidx.media3.datasource.DataSpec,
                isReadingFromCache: Boolean
            ) {
                val http = source as? androidx.media3.datasource.HttpDataSource ?: return
                val referer = lastAppliedStreamHeaders["Referer"]
                Log.d(
                    "AudioPlayer",
                    "HTTP ${http.responseCode} ${dataSpec.uri}${referer?.let { " Referer=$it" } ?: ""}"
                )
            }

            override fun onBytesTransferred(
                source: androidx.media3.datasource.DataSource,
                dataSpec: androidx.media3.datasource.DataSpec,
                isReadingFromCache: Boolean,
                bytesTransferred: Int
            ) = Unit

            override fun onTransferEnd(
                source: androidx.media3.datasource.DataSource,
                dataSpec: androidx.media3.datasource.DataSpec,
                isReadingFromCache: Boolean
            ) = Unit
        })

    /**
     * The player factory actually used: the injected test one, or the
     * production ExoPlayer builder wired to [httpDataSourceFactory].
     */
    private val playerFactory: PlayerFactory = injectedPlayerFactory
        ?: PlayerFactory { playerContext -> buildProductionPlayer(playerContext) }

    /**
     * Production ExoPlayer wired to the manager's own [httpDataSourceFactory]
     * (spec-13 T2).
     *
     * Phase 2.5 hotfix (SEC-004, SEC-018, SEC-019 in the audit report): drop
     * cross-protocol redirects so a cleartext downgrade via 4read is
     * impossible, drop the hardcoded "SM-S918B" User-Agent that leaks a
     * developer's device model, and remove the 4read.org Referer leak that
     * archive.org uses to correlate playback.
     *
     * The HTTP factory is the manager's own instance so its default request
     * properties (per-source Referer for the playerjs CDN) can be set per
     * book right before each chapter prepare. DefaultDataSource wraps it so
     * file:// and content:// URIs from locally-imported books (spec #8 T7 /
     * Block 4) are read via FileDataSource/ContentDataSource instead of being
     * forced through HTTP.
     */
    private fun buildProductionPlayer(playerContext: Context): Player {
        // #528 — a body that cannot be the chapter is tried once more and then
        // refused; see [BodyObserver].
        val expectation: (androidx.media3.datasource.DataSpec, Long) -> Pair<Long, Long>? =
            { dataSpec, length ->
                // #814 — прилад, а не лік: довжина КОЖНОГО відкритого тіла.
                //
                // Досі в лозі було видно лише «HTTP 200», і тому двадцять
                // раундів ми гадали: curl віддає 51 МБ, а плеєр показує 52
                // секунди — і ніхто не бачив, ЩО САМЕ отримав застосунок.
                // #814 — position і запитувана довжина: без них «625 КБ»
                // однаково виглядає і як врізка, і як хвіст великого файлу,
                // запитаний з позиції. З ними видно одразу.
                Log.d(
                    "AudioPlayer",
                    "body len=${length}B pos=${dataSpec.position} req=${dataSpec.length} ${dataSpec.uri}"
                )
                suspiciousBody(dataSpec, length)?.also { (stored, implied) ->
                    Log.w(
                        "AudioPlayer",
                        "substituted body ${dataSpec.uri}: stored=${stored}s implied=${implied}s"
                    )
                }
            }
        val guardedHttpFactory = BodyObserverFactory(httpDataSourceFactory, expectation)
        val dataSourceFactory = DefaultDataSource.Factory(playerContext, guardedHttpFactory)
        val audioAttr = AudioAttributes.Builder()
            .setContentType(C.AUDIO_CONTENT_TYPE_SPEECH)
            .setUsage(C.USAGE_MEDIA)
            .build()
        val renderersFactory = object : androidx.media3.exoplayer.DefaultRenderersFactory(playerContext) {
            override fun buildVideoRenderers(
                context: android.content.Context,
                extensionRendererMode: Int,
                mediaCodecSelector: androidx.media3.exoplayer.mediacodec.MediaCodecSelector,
                enableDecoderFallback: Boolean,
                eventHandler: android.os.Handler,
                eventListener: androidx.media3.exoplayer.video.VideoRendererEventListener,
                allowedVideoJoiningTimeMs: Long,
                out: java.util.ArrayList<androidx.media3.exoplayer.Renderer>
            ) {
                // Do not build video renderers for an audio-only app. This
                // prevents MediaCodec resource queries that fail on some
                // device/emulator environments.
            }
        }.setEnableDecoderFallback(true)

        return ExoPlayer.Builder(playerContext, renderersFactory)
            .setMediaSourceFactory(DefaultMediaSourceFactory(dataSourceFactory))
            .setAudioAttributes(audioAttr, true)
            .setWakeMode(C.WAKE_MODE_LOCAL)
            // Issue #752: the notification's system transport must match the
            // in-app and widget seek controls (-15 s / +30 s).
            .setSeekBackIncrementMs(SEEK_BACK_INCREMENT_MS)
            .setSeekForwardIncrementMs(SEEK_FORWARD_INCREMENT_MS)
            // #1050 — the Bluetooth output can vanish (headset off, walk out
            // of range, car shuts down). Without this Media3 keeps rendering
            // into a device that is gone: the listener hears nothing and the
            // app still claims it is playing. The platform behaviour for this
            // flag is PAUSE, which is what the report asked for and what the
            // listener expects — switching to the phone speaker instead would
            // need a custom AudioDeviceCallback and a device-picking policy.
            .setHandleAudioBecomingNoisy(true)
            .build()
    }

    /**
     * #528 — the guard on the stream body, and the whole of its force.
     *
     * It exists because the CDN intermittently answers a chapter request with
     * a ~52-second interstitial under HTTP 200. The substitution is
     * intermittent, which is the lever: one more knock on the same URL
     * usually returns the real file. So this tries twice and then REFUSES —
     * but only ever on a duration the book's own chapters corroborate, so the
     * poisoned single row that the same substitution leaves behind can never
     * make us refuse an honest file.
     *
     * Media3 dropped `DataSource.getContentLength()`, so the body's size is
     * only visible at `open()` — hence a forwarding wrapper rather than a
     * check in the transfer listener. It changes nothing else: the delegate's
     * return value is forwarded untouched.
     */
    internal class BodyObserverFactory(
        private val delegate: androidx.media3.datasource.DataSource.Factory,
        private val expectation: (androidx.media3.datasource.DataSpec, Long) -> Pair<Long, Long>?
    ) : androidx.media3.datasource.DataSource.Factory {
        override fun createDataSource(): androidx.media3.datasource.DataSource =
            BodyObserver(delegate.createDataSource(), expectation)
    }

    internal class BodyObserver(
        private val delegate: androidx.media3.datasource.DataSource,
        private val expectation: (androidx.media3.datasource.DataSpec, Long) -> Pair<Long, Long>?
    ) : androidx.media3.datasource.DataSource {

        override fun open(dataSpec: androidx.media3.datasource.DataSpec): Long =
            StreamBodyGuard.accept(
                uri = dataSpec.uri.toString(),
                open = { delegate.open(dataSpec) },
                close = { delegate.close() },
                expectation = { length -> expectation(dataSpec, length) }
            )

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
            delegate.read(buffer, offset, length)

        override fun addTransferListener(
            transferListener: androidx.media3.datasource.TransferListener
        ) = delegate.addTransferListener(transferListener)

        override fun getUri(): android.net.Uri? = delegate.uri

        override fun close() = delegate.close()

        override fun getResponseHeaders(): Map<String, List<String>> = delegate.responseHeaders
    }

    /**
     * #528 — is the body that just opened physically too small to be the
     * chapter we asked for?
     *
     * @return the duration we know for the chapter and the duration the body
     * implies, or null when this response is not evidence of anything.
     */
    internal fun suspiciousBody(
        dataSpec: androidx.media3.datasource.DataSpec,
        contentLength: Long
    ): Pair<Long, Long>? {
        if (contentLength <= 0L) return null
        // Only the request that OPENS the chapter. A seek inside it asks for a
        // byte range and gets back a remainder, which is legitimately small —
        // comparing that against the whole chapter would cry wolf on every
        // skip.
        if (dataSpec.position != 0L) return null
        val state = _playerState.value
        if (state.currentStreamUrl.isBlank() ||
            dataSpec.uri.toString() != state.currentStreamUrl
        ) {
            return null
        }
        val stored = state.chapters.getOrNull(state.currentChapterIndex)?.durationSeconds ?: return null
        // #528 — the stored duration is only evidence when the book's own
        // chapters corroborate it. A lone poisoned row corroborated by
        // nothing must never justify refusing a body.
        val siblings = state.chapters
            .filterIndexed { index, _ -> index != state.currentChapterIndex }
            .map { it.durationSeconds }
        val trusted = ChapterDurationConsensus.trustedSeconds(stored, siblings) ?: return null
        if (!StreamSizeDurationCheck.impliesImpossibleSmallBody(trusted, contentLength)) return null
        return trusted to StreamSizeDurationCheck.impliedSeconds(contentLength)
    }

    /**
     * Test seam: the stream headers most recently applied to
     * [httpDataSourceFactory] (empty for sources that need none).
     */
    internal var lastAppliedStreamHeaders: Map<String, String> = emptyMap()

    /** Access for [PlaybackService] to build its [androidx.media3.session.MediaSession]. */
    val player: Player get() = ensurePlayerCreated()

    /**
     * ADR-0024 (#362): the cast controller installs itself here once at
     * composition time; null (tests, pre-cast builds) means every command
     * behaves exactly as before. The hook is consulted only through
     * [castEngineHook] branch points.
     */
    internal fun attachCastHook(hook: CastEngineHook?) {
        castEngineHook = hook
    }

    private var castEngineHook: CastEngineHook? = null

    val isCasting: Boolean
        get() = castEngineHook?.isActive == true

    /** Read-only snapshot the cast controller needs to build its playlist. */
    internal fun castSnapshot(): PlayerState = _playerState.value

    internal fun playableTracksForCast(): List<SourceCatalog.PlayableChapter> = playableChapters.toList()

    /**
     * #1750 — the cast takeover owns audio now. Stop the local engine WITHOUT
     * the public [pause] side effects: no PAUSE event, no `pausedAt` marker,
     * no smart rewind and no progress write. The receiver mirror becomes the
     * only source of truth for play state and position.
     */
    internal fun activateCastTakeover() {
        // A pending local resolution or recovery may complete after the receiver takes over.
        prepareRequestId++
        prepareTimeoutJob?.cancel()
        releaseAudioEffects()
        shouldAutoPlay = false
        stopActualListening()
        mediaPlayer?.let { mp ->
            try {
                mp.pause()
            } catch (e: Exception) {
                Log.e("AudioPlayer", "Error stopping local engine for cast takeover", e)
            }
        }
        _playerState.value = _playerState.value.copy(
            isPlaying = false,
            isBuffering = false,
            castSessionOutcome = null
        )
    }

    /**
     * #1752 — hand playback back to the phone after a cast session ends.
     *
     * [prepareChapter] clears [PlayerState.lastErrorMsg] on every local
     * prepare, so the listener-facing outcome is written AFTER it. `null`
     * means the takeover never became active, so there is nothing to report.
     */
    internal fun finishCastHandback(
        outcome: CastSessionOutcome?,
        chapterIndex: Int,
        positionMs: Long,
        playbackSpeed: Float
    ) {
        mirrorCastState {
            it.copy(isPlaying = false, isBuffering = false, playbackSpeed = playbackSpeed)
        }
        runCatching { prepareChapter(chapterIndex, positionMs, autoPlay = false) }
        _playerState.value = _playerState.value.copy(castSessionOutcome = outcome)
    }

    /**
     * ADR-0024 (#362): the receiver is the truth while it plays — the cast
     * controller mirrors position, play state and chapter index into the ONE
     * StateFlow the UI, the progress tracker and the persistence path read,
     * so Listening State stays written from a single place.
     */
    /** Actual receiver status only; transport commands and error/UI mirrors are not evidence. */
    fun reportActualCastPlayback(isPlaying: Boolean, isBuffering: Boolean,
        receiverBookId: String? = null, receiverChapterIndex: Int? = null, receiverPositionMs: Long? = null) {
        val state = _playerState.value
        val ownChapter = receiverBookId == state.currentBook?.id && receiverBookId != null &&
            receiverChapterIndex != null && receiverChapterIndex in state.chapters.indices
        if (isCasting && ownChapter && receiverPositionMs != null && receiverPositionMs >= 0L) {
            actualCastPosition = CastPositionEvidence(receiverBookId!!, receiverChapterIndex!!,
                loadRequestSequence, receiverPositionMs)
            if (!isBuffering && pendingRewind?.let {
                    it.bookId == receiverBookId && it.load == loadRequestSequence
                } == true) {
                saveCurrentProgressToDb(confirmedCastPosition = actualCastPosition)
            }
            val checkpoint = pendingManualProgressCheckpoint
            if (!isBuffering && checkpoint != null && checkpoint.requestId == prepareRequestId &&
                receiverChapterIndex == checkpoint.chapterIndex) {
                pendingManualProgressCheckpoint = null
                saveCurrentProgressToDb(expectedPrepareRequestId = prepareRequestId,
                    confirmedCastPosition = actualCastPosition)
            }
            val terminal = actualCastTerminal
            if (terminal != null && (isPlaying || terminal.chapterIndex != receiverChapterIndex ||
                    terminal.positionMs != receiverPositionMs)) {
                actualCastTerminal = null
                _playerState.value = state.copy(currentChapterIndex = receiverChapterIndex,
                    currentPositionMs = receiverPositionMs)
            }
        }
        val playing = isCasting && isPlaying && !isBuffering && state.currentBook != null &&
            (receiverBookId == null || ownChapter)
        val wasPlaying = actualCastPlaying
        actualCastPlaying = playing
        if (playing) {
            actualCastStartedLoadRequest = loadRequestSequence
            actualCastTerminal = null
        }
        // #1173: the receiver is the evidence — cast time is booked only while
        // it really plays, and the book is the one the receiver mirrors.
        updateActualListening(playing, state.currentBook?.id, offline = false, cast = true)
        if (playing && !wasPlaying) onActualPlaybackStarted(false)
    }

    /** Actual finished receiver media bound to the current book’s logical chapter. */
    fun reportActualCastCompletion(bookId: String, chapterIndex: Int,
        receiverDurationMs: Long = 0L, receiverPositionMs: Long = 0L) {
        val state = _playerState.value
        if (!isCasting || state.currentBook?.id != bookId || state.chapters.isEmpty() ||
            actualCastStartedLoadRequest != loadRequestSequence || chapterIndex != state.chapters.lastIndex) return
        // Consume actual playback evidence, so duplicate FINISHED cannot undo a later seek.
        // A new owned PLAYING can update the end again; the writer still dedupes history/awards.
        actualCastStartedLoadRequest = null
        val confirmed = actualCastPosition?.takeIf {
            it.bookId == bookId && it.chapterIndex == chapterIndex && it.loadRequest == loadRequestSequence
        }
        val finalPosition = when {
            receiverDurationMs > 0L -> receiverDurationMs
            receiverPositionMs > 0L -> receiverPositionMs
            else -> confirmed?.positionMs ?: 0L
        }
        _playerState.value = state.copy(currentChapterIndex = chapterIndex,
            durationMs = receiverDurationMs.takeIf { it > 0L }
                ?: state.durationMs.takeIf { state.currentChapterIndex == chapterIndex } ?: 0L)
        actualCastTerminal = CastTerminalEvidence(bookId, chapterIndex, loadRequestSequence,
            finalPosition, _playerState.value.durationMs)
        onChapterCompleted(finalPosition) // The same completion/progress/event writer as the local engine.
    }

    /** Snapshot the paused local handback before clearing the receiver's evidence. */
    fun captureCastResumePosition(reportedChapterIndex: Int, reportedPositionMs: Long): Pair<Int, Long> {
        val terminal = actualCastTerminal?.takeIf {
            it.bookId == _playerState.value.currentBook?.id && it.loadRequest == loadRequestSequence
        }
        return terminal?.let { it.chapterIndex to it.positionMs } ?: (reportedChapterIndex to reportedPositionMs)
    }

    /** Re-observing the receiver of the same active Cast session, with no fresh playback proof. */
    fun resumeActualCastReceiverObservation() = resetActualCastReceiverEvidence(preserveTerminalPosition = true)

    /** Early session teardown may retain checkpoints until handback. */
    internal fun resetActualCastReceiverEvidence(preserveTerminalPosition: Boolean = false) {
        actualCastPosition = null
        // A reconnect invalidates live status, but the same load still owns its queued writes.
        if (!preserveTerminalPosition) {
            lastCastCheckpoint = null
            castSampleAtLastSave = null
            actualCastTerminal = null
        }
        actualCastStartedLoadRequest = null
        stopActualListening()
    }

    private data class CastPositionEvidence(val bookId: String, val chapterIndex: Int,
        val loadRequest: Long, val positionMs: Long)
    private data class CastTerminalEvidence(val bookId: String, val chapterIndex: Int,
        val loadRequest: Long, val positionMs: Long, val durationMs: Long)
    private var actualCastTerminal: CastTerminalEvidence? = null
    private var actualCastPosition: CastPositionEvidence? = null
    private var castSampleAtLastSave: CastPositionEvidence? = null
    private var lastCastCheckpoint: CastPositionEvidence? = null
    private var actualCastPlaying = false
    private var actualCastStartedLoadRequest: Long? = null

    private fun stopActualListening() {
        actualCastPlaying = false
        updateActualListening(playing = false, bookId = null, offline = false, cast = false)
    }

    internal fun mirrorCastState(transform: (PlayerState) -> PlayerState) {
        val mirrored = transform(_playerState.value)
        val terminal = actualCastTerminal?.takeIf {
            it.bookId == mirrored.currentBook?.id && it.loadRequest == loadRequestSequence
        }
        // CastPlayer may emit IDLE/index0/position0 after raw FINISHED. Preserve
        // the confirmed terminal state until transport intent or real receiver movement.
        _playerState.value = if (isCasting && terminal != null && !mirrored.isPlaying) {
            mirrored.copy(currentChapterIndex = terminal.chapterIndex,
                currentPositionMs = terminal.positionMs, durationMs = terminal.durationMs)
        } else mirrored
    }

    /** Chapter currently loaded on the player; used by the single listener. */
    private var currentChapter: ChapterEntity? = null

    /** The current book's chapter→track pairing (ADR-0007). */
    private var playableChapters: List<SourceCatalog.PlayableChapter> = emptyList()

    private fun replacePlayableQueue(bookId: String, next: List<SourceCatalog.PlayableChapter>) {
        // CastPlayer and its proxy retain the exact playlist installed at takeover.
        // Never send an index from a different queue to that receiver.
        castEngineHook?.takeIf { it.isActive }?.let { hook ->
            if (_playerState.value.currentBook?.id != bookId || next.size != playableChapters.size ||
                next.indices.any { i ->
                    next[i].chapter.id != playableChapters[i].chapter.id ||
                        next[i].track?.url != playableChapters[i].track?.url
                }
            ) hook.stopAndClear()
        }
        playableChapters = next
    }

    /** The physical track of the currently loaded chapter (null = no stream). */
    private var currentTrack: SourceTrackEntity? = null

    /**
     * Spec-32 T4 (#234): how many self-heal retries the CURRENT chapter
     * prepare has already spent ([StreamHealPolicy.MAX_HEAL_ATTEMPTS] at
     * most). Reset by every user-initiated prepare; the heal retry itself
     * re-prepares with the budget intact, so a dead fresh URL cannot loop.
     */
    private var healAttemptsForChapter = 0

    /**
     * #504 — how many fallback swaps the CURRENT chapter prepare has already
     * spent ([PlaybackFallbackPolicy.MAX_FALLBACK_ATTEMPTS] at most). Reset
     * together with the heal budget by every user-initiated prepare; the
     * fallback re-prepare passes FALSE so a dead fallback URL cannot loop.
     */
    private var fallbackAttemptsForChapter = 0

    // Issue #381: user-facing failure texts moved out of code into
    // strings_accessibility_player.xml (Ukrainian-first, TalkBack-friendly).
    // The UNAVAILABLE ones keep «недоступна» in their wording even though the
    // UI now branches on [PlaybackErrorKind], not on the substring.

    /** Spec-32 T4 (#234) — honest state after an exhausted heal budget. */
    private fun healFailedDetail(): String =
        context.getString(R.string.a11y_player_error_heal_failed)

    /**
     * The honest state for a book with NO resolved chapters — the source page
     * never served playerjs audio at all (2026-08-26 device bug).
     */
    private fun unavailableBookDetail(): String =
        context.getString(R.string.a11y_player_error_book_unavailable)

    /** Whether the current prepare should auto-start once READY. */
    private var shouldAutoPlay: Boolean = false

    /**
     * Resume position to seek EXACTLY ONCE after the next READY transition,
     * or -1 when nothing is pending.
     *
     * Root cause of the 2026-08-08 device bug (resume seek loop): the READY
     * listener used to call `mp.seekTo(_playerState.currentPositionMs)` on
     * EVERY READY. When resuming at a saved position > 0 the state position
     * never advances while the player is in BUFFERING, so every READY re-issued
     * the same seek -> READY -> seek -> BUFFERING -> READY forever (device
     * logcat: buffered position kept resetting to the frozen resume position
     * 452000). Seeking is now a consumed one-shot: [prepareChapter],
     * [seekTo] while buffering and [applySmartRewindIfNeeded] arm it, the READY
     * listener fires it once and disarms.
     */
    private var pendingResumeSeekMs: Long = -1L

    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private val actualListeningClock = ActualListeningClock(monotonicNow) { millis ->
        reportListeningObservation(
            ListeningObservation.Played(
                millis = millis,
                bookId = listeningBookId,
                offline = listeningOffline,
                cast = listeningCast
            )
        )
    }

    /**
     * #1173 (T9) — one observation to the app-owned queue, or straight to the
     * store when the host has no queue. The fallback covers the WHOLE channel:
     * were it only on [ListeningObservation.Played], such a host would open
     * sessions it could never close.
     */
    private fun reportListeningObservation(observation: ListeningObservation) {
        val recorder = onListeningObservation
        if (recorder != null) recorder(observation)
        else scope.launch(ioDispatcher) { listeningState.recordActualListeningTime(observation) }
    }

    // --- #1173 (T9): the evidence of the interval the clock counts right now --
    // Captured where it is OBSERVED — the local file/content URI really playing
    // in [Player.Listener.onIsPlayingChanged], the receiver really PLAYING in
    // [reportActualCastPlayback] — never `book.isDownloaded` and never the
    // `isCasting` flag (ADR-0014, ADR-0060). The book is captured at the same
    // moment: a load swaps `currentBook` before the previous interval is
    // flushed, so reading it later would attribute the time to the wrong book.

    /** The book of the interval the clock counts; null when nothing is counted. */
    private var listeningBookId: String? = null
    private var listeningOffline = false
    private var listeningCast = false

    /**
     * Starts/stops the verified clock with the evidence of THIS interval.
     * Evidence that changed mid-interval (a receiver taking over locally
     * playing audio, or the other way round) closes the old interval exactly
     * here and opens a new one, so cast time is never booked as offline time
     * and the total stays exactly the time that played.
     */
    private fun updateActualListening(playing: Boolean, bookId: String?, offline: Boolean, cast: Boolean) {
        val changed = listeningBookId != null &&
            (bookId != listeningBookId || offline != listeningOffline || cast != listeningCast)
        if (playing && changed) actualListeningClock.update(false)
        if (playing) {
            listeningBookId = bookId
            listeningOffline = offline
            listeningCast = cast
        }
        actualListeningClock.update(playing)
        // The flush above already reported the interval; only now is the
        // evidence of the NEXT one unknown again.
        if (!playing) {
            listeningBookId = null
            listeningOffline = false
            listeningCast = false
        }
    }

    /**
     * Read synchronously during Played, before the UI ticker publishes its next
     * position and before a seek changes the engine. Zero keeps elapsed time
     * but claims no coverage when this interval has no matching position.
     */
    internal fun listeningEndMs(edition: String): Long {
        val state = _playerState.value
        if (edition != listeningBookId || edition != state.currentBook?.id) return 0L
        val index = state.currentChapterIndex
        val chapter = state.chapters.getOrNull(index) ?: return 0L
        val position = if (listeningCast) {
            actualCastTerminal?.takeIf {
                it.bookId == edition && it.chapterIndex == index && it.loadRequest == loadRequestSequence
            }?.positionMs ?: actualCastPosition?.takeIf {
                it.bookId == edition && it.chapterIndex == index && it.loadRequest == loadRequestSequence
            }?.positionMs
        } else {
            if (chapter.id != currentChapter?.id) return 0L
            runCatching { mediaPlayer?.currentPosition }.getOrNull()
        }
        if (position == null || position <= 0L) return 0L
        return state.chapters.asSequence().take(index).sumOf { it.durationSeconds } * 1000L + position
    }

    /** #1173 — the engine stopped (not paused): the open session is over. */
    private fun reportListeningStopped() = reportListeningObservation(ListeningObservation.Stopped)


    // Spec-22 T4 / #1749, #1756: keep the home-screen widget live. The content
    // reads its frame from Glance's DataStore snapshot (WidgetSnapshotCodec),
    // so the sampler must publish a new snapshot — updateAll alone only extends
    // an active session and never re-runs provideGlance. Discrete transitions
    // repaint at once; position-only progress is throttled to one repaint per
    // 15 s instead of the old 2 s poll. A null book is observed too: closing
    // the book must replace the playing frame with the empty one, while the
    // first cold-start observation still leaves the fallback frame alone.
    // Fire-and-forget — a failing widget must never break playback.
    init {
        if (widgetSyncEnabled) {
            scope.launch {
                val sampler = WidgetSnapshotSampler()
                playerState.collect { state ->
                    val snapshot = sampler.nextSnapshot(
                        WidgetStateMapper.mapFromPlayerState(state),
                        monotonicNow()
                    ) ?: return@collect
                    withContext(Dispatchers.IO) {
                        try {
                            publishWidgetSnapshot(context, snapshot)
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (e: Exception) {
                            Log.w("AudioPlayer", "widget snapshot update failed", e)
                        }
                    }
                }
            }
        }
    }

    private var updateProgressJob: Job? = null
    /** Issue #752: debounces the automatic per-book speed save. */
    private var preferredSpeedSaveJob: Job? = null
    private var preferredSpeedSaveBookId: String? = null
    // #1573 — countdown, fade, shake, re-arm and finish effects live in one
    // deep module; the manager only starts/stops/extends and mirrors its state.
    private val sleepTimerModule: SleepTimerModule by lazy { createSleepTimerModule() }
    private val _sleepTimerNotices = MutableSharedFlow<SleepTimerNotice>(extraBufferCapacity = 2)
    val sleepTimerNotices: SharedFlow<SleepTimerNotice> = _sleepTimerNotices.asSharedFlow()
    private val _playbackStarted = MutableSharedFlow<PlaybackStarted>(extraBufferCapacity = 1)
    val playbackStarted: SharedFlow<PlaybackStarted> = _playbackStarted.asSharedFlow()
    private var prepareTimeoutJob: Job? = null

    /** Global playback preferences (wayfinder #26): default speed etc. */
    private val playbackSettings = settings ?: PlaybackSettings(context)
    private var audioEffectsEditionId: String? = null

    /** Controller API: only an explicit call opts the current Edition into an effect. */
    fun setVolumeBoostEnabled(enabled: Boolean) = updateAudioEffects(
        _playerState.value.audioEffects.copy(volumeBoost = enabled))

    fun setSilenceSkipEnabled(enabled: Boolean) = updateAudioEffects(
        _playerState.value.audioEffects.copy(skipSilence = enabled))

    private fun updateAudioEffects(effects: EditionAudioEffects) {
        val editionId = audioEffectsEditionId ?: return
        playbackSettings.setAudioEffects(editionId, effects)
        _playerState.value = _playerState.value.copy(audioEffects = effects)
        applyAudioEffects()
    }

    fun clearEditionAudioEffects() {
        playbackSettings.clearEditionAudioEffects()
        _playerState.value = _playerState.value.copy(audioEffects = EditionAudioEffects())
        applyAudioEffects()
    }

    private fun releaseAudioEffects() {
        runCatching { audioEffectsController.release() }
        _playerState.value = _playerState.value.copy(appliedAudioEffects = AppliedAudioEffects())
    }

    private fun applyAudioEffects() {
        val mp = mediaPlayer
        if (audioEffectsEditionId == null || isCasting || mp == null || _playerState.value.currentBook == null) {
            releaseAudioEffects()
            return
        }
        val applied = runCatching { audioEffectsController.apply(mp, _playerState.value.audioEffects) }
            .getOrElse { releaseAudioEffects(); AppliedAudioEffects() }
        _playerState.value = _playerState.value.copy(appliedAudioEffects = applied)
    }

    /** Wall-clock epoch of the last in-session pause (wayfinder #25). */
    private var pausedAtEpochMs: Long? = null
    // ADR-0003: while the seek is in flight, the in-memory pause belongs to
    // this token. Only a confirmed checkpoint retires it with the stored pause.
    private data class PendingRewind(
        val bookId: String,
        val load: Long,
        val pausedAt: Long,
        val targetMs: Long,
        val fromMs: Long,
        val chapterId: String?,
        val prepare: Long,
        var checkpointConfirmed: Boolean = false,
        var seekLanded: Boolean = false,
        var lastActiveSampleMs: Long? = null
    )

    private var pendingRewind: PendingRewind? = null

    // --- Spec-16 T2: listening-segment bookkeeping for the capture filter ---
    // The player asks PlaybackEventFilter before recording a transition; these
    // three markers answer its questions without touching the wall clock twice.

    /** When the current listening segment started (load/resume); null while paused. */
    private var playbackSegmentStartMs: Long? = null

    /** The last prepared chapter index; null before the first prepare. */
    private var lastPreparedChapterIndex: Int? = null

    /** Guards the end-of-book completion so the trail records it exactly once. */
    private var completionLogged = false

    // ADR-0007: source-switch tracking is gone — progress/bookmarks are keyed
    // by the Edition, so loading the same book from another source is not a
    // listening-state transition anymore (no SOURCE_SWITCH event).
    private var lastLoadedBookId: String? = null

    /** Position history for the "Повернутися" undo action (wayfinder #25). */
    private val seekHistory = SeekHistory()

    private fun getPlayerContext(): Context {
        return context.applicationContext
    }

    init {
        startProgressTracker()
    }

    /** Creates the player exactly once; subsequent calls return the same instance. */
    private fun ensurePlayerCreated(): Player {
        mediaPlayer?.let { return it }
        return playerFactory.create(getPlayerContext()).also { mp ->
            mp.addListener(playerListener)
            mediaPlayer = mp
            applyAudioEffects()
        }
    }

    /**
     * Single listener attached once at player creation. Unlike the old
     * per-prepare listener, this one reads the "current chapter" state instead
     * of closing over a chapter local.
     */
    private val playerListener = object : Player.Listener {
        /**
         * #1050 — Media3 pauses on its own when the output device disappears
         * (`setHandleAudioBecomingNoisy`), and that pause does NOT go through
         * [pause]. Without this the app kept `isPlaying = true` and the
         * transport button showed "playing" over silence.
         *
         * Deliberately NOT recording [pausedAtEpochMs] and NOT recording a
         * PAUSE event: the listener did not step away, their headphones did.
         * Smart Rewind answers "how long was I away", and a dead battery is not
         * an absence — rewinding for it would be a surprise, not a courtesy.
         * Leaving both untouched makes that true by construction.
         */
        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            if (isCasting) return
            if (!playWhenReady &&
                (reason == Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY ||
                    reason == Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS)
            ) {
                shouldAutoPlay = false
                _playerState.value = _playerState.value.copy(isPlaying = false)
            }
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            if (isCasting) return // The paused local engine is not the active receiver.
            val engine = mediaPlayer ?: return
            // Ignore stale callbacks queued by an earlier prepare/pause.
            if (engine.isPlaying != isPlaying) return

            // #1413 — the ENGINE now has a voice in the transport state.
            //
            // play() sets `isPlaying = true` optimistically, BEFORE the engine
            // starts. When the stream never actually starts — the usual case
            // is an expired signed YouTube URL after a pause — nothing ever
            // corrected it, so the button stuck on "playing" and the listener
            // had to tap twice (the first tap turned into an unnoticed pause).
            //
            // Only a settled, non-transitioning engine may correct the state:
            // buffering is a transition (seek / next chapter / re-prepare), not
            // a stop, and flipping the button on every seek would be a worse
            // defect than the one being fixed.
            if (TransportStateReconciliation.shouldClearPlayback(
                    engineIsPlaying = engine.isPlaying,
                    transportIsPlaying = _playerState.value.isPlaying,
                    transportIsBuffering = _playerState.value.isBuffering,
                    enginePlaybackState = engine.playbackState
                )
            ) {
                _playerState.value = _playerState.value.copy(isPlaying = false)
            }

            if (!isPlaying) { stopActualListening(); return }
            if (!_playerState.value.isPlaying || _playerState.value.isBuffering) return
            val bookId = _playerState.value.currentBook?.id ?: return
            val mediaUrl = mediaPlayer?.currentMediaItem
                ?.localConfiguration
                ?.uri
                ?.toString()
                .orEmpty()
            if (mediaUrl.isBlank()) return
            val localFile = mediaUrl.startsWith("file:") && SmartRetryPolicy.localFileReady(currentTrack?.localFilePath)
            val localDocument = mediaUrl.startsWith("content:") && mediaUrl == currentTrack?.url &&
                playableChapters.getOrNull(_playerState.value.currentChapterIndex)?.sourceId == "local"
            // #1173 (T9): the STRONG offline proof — the local file/content URI
            // is what really plays. `book.isDownloaded` says a download once
            // existed, not that this audio came from disk (ADR-0014).
            updateActualListening(playing = true, bookId = bookId, offline = localFile || localDocument, cast = false)
            onActualPlaybackStarted(localFile || localDocument)
            _playbackStarted.tryEmit(
                PlaybackStarted(
                    bookId = bookId,
                    chapterIndex = _playerState.value.currentChapterIndex,
                    mediaUrl = mediaUrl,
                    chapterId = _playerState.value.chapters.getOrNull(_playerState.value.currentChapterIndex)?.id,
                    sourceId = currentTrack?.sourceId.orEmpty(),
                    providerId = _playerState.value.currentSourceId,
                    sourceUrl = playableChapters.getOrNull(_playerState.value.currentChapterIndex)?.sourceUrl,
                    load = loadRequestSequence,
                    catalogInstall = currentCatalogInstall
                )
            )
        }

        override fun onAudioSessionIdChanged(audioSessionId: Int) {
            applyAudioEffects()
        }

        override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
            val pending = pendingRewind ?: return
            if (isCasting || (reason != Player.DISCONTINUITY_REASON_SEEK &&
                reason != Player.DISCONTINUITY_REASON_SEEK_ADJUSTMENT)) return
            val state = _playerState.value
            if (pending.bookId == state.currentBook?.id && pending.load == loadRequestSequence &&
                pending.prepare == prepareRequestId && pending.chapterId == state.chapters.getOrNull(state.currentChapterIndex)?.id &&
                newPosition.positionMs >= 0L && mediaPlayer?.currentMediaItem != null &&
                newPosition.mediaItem == mediaPlayer?.currentMediaItem &&
                (reason == Player.DISCONTINUITY_REASON_SEEK_ADJUSTMENT || newPosition.positionMs == pending.targetMs)) {
                pending.seekLanded = true
            }
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            if (playbackState != Player.STATE_READY && !isCasting) stopActualListening()
            // READY only ends the current wait. A resume seek or a depleted
            // stream can BUFFER again without another prepareChapter call.
            if (playbackState == Player.STATE_BUFFERING && !isCasting) {
                _playerState.value = _playerState.value.copy(isBuffering = true)
                armBufferingTimeout()
            }
            if (playbackState == Player.STATE_READY) {
                prepareTimeoutJob?.cancel()
                // #1750: while a receiver is active it owns the play state and
                // position. A late LOCAL READY must not resurrect the phone
                // engine beside it, nor overwrite the mirrored state.
                if (!isCasting) {
                    val mp = mediaPlayer ?: return
                    // #471: the local verdict is one shared decision
                    // ([SmartRetryPolicy.localAddressReady]) — the retry policy
                    // can never disagree with what the engine actually plays.
                    val isLocal = SmartRetryPolicy.localAddressReady(currentTrack?.localFilePath, currentTrack?.url)
                    _playerState.value = _playerState.value.copy(
                        isBuffering = false,
                        durationMs = if (mp.duration > 0) mp.duration else _playerState.value.durationMs,
                        audioEngineMode = if (isLocal) "Offline Local File" else "4read Direct Stream"
                    )
                    // Persist the real chapter duration once the stream reports it,
                    // so the book's total duration is honest instead of a seeded
                    // placeholder ("4:00:00" for every catalogue book).
                    persistRealDurationIfKnown(mp.duration)
                    applyPlaybackSpeed(_playerState.value.playbackSpeed)
                    applyAudioEffects()
                    val validDur = if (mp.duration > 0) mp.duration else _playerState.value.durationMs
                    // One-shot resume seek (see [pendingResumeSeekMs]): fire it once
                    // and consume it. Never seek from the live state position here -
                    // that re-armed on every READY and stalled resume forever.
                    val pendingSeek = pendingResumeSeekMs
                    pendingResumeSeekMs = -1L
                    var checkpointPositionReady = pendingSeek < 0L
                    // An explicit skip may land exactly at the chapter end.
                    // Positions beyond the resolved duration remain stale resumes.
                    if (validDur > 0 && pendingSeek >= 0 && pendingSeek <= validDur) {
                        try {
                            mp.seekTo(pendingSeek)
                            checkpointPositionReady = true
                        } catch (_: Exception) {}
                    }
                    if (!checkpointPositionReady) pendingManualProgressCheckpoint = null
                    if (shouldAutoPlay || _playerState.value.isPlaying) {
                        try {
                            mp.play()
                            _playerState.value = _playerState.value.copy(isPlaying = true)
                        } catch (e: Exception) {
                            Log.e("AudioPlayer", "Error starting after prepare", e)
                        }
                    } else {
                        _playerState.value = _playerState.value.copy(isPlaying = false)
                    }
                    if (pendingManualProgressCheckpoint?.requestId == prepareRequestId && !_playerState.value.isBuffering) {
                        pendingManualProgressCheckpoint = null
                        saveCurrentProgressToDb(expectedPrepareRequestId = prepareRequestId, confirmedLocal = true)
                    }
                }
            } else if (playbackState == Player.STATE_ENDED) {
                // #1750: a local ENDED may still arrive after the takeover;
                // only the receiver's owned FINISHED may advance the book.
                if (!isCasting) onChapterCompleted()
            }
        }

        override fun onPlayerError(error: PlaybackException) {
            if (isCasting) return
            prepareTimeoutJob?.cancel()
            Log.w("AudioPlayer", "Stream playback error (${error.errorCodeName}) for URL: ${currentTrack?.url}")
            // #2062 — a local import's by-reference document may lose its SAF
            // grant. Do not guess from the scheme or treat every content://
            // error as a lost import: confirm on IO that the document really
            // cannot open, and only then show the local-access recovery card.
            val localDocumentUrl = currentTrack?.url?.takeIf { url ->
                SmartRetryPolicy.isLocalDocumentAddress(url) &&
                    !SmartRetryPolicy.localFileReady(currentTrack?.localFilePath) &&
                    playableChapters.getOrNull(_playerState.value.currentChapterIndex)?.sourceId == "local"
            }
            if (localDocumentUrl != null) {
                confirmLocalDocumentFailure(error, localDocumentUrl)
                return
            }
            val responseCode = StreamHealPolicy.responseCodeOf(error)
            // Refuse the redirect, not the original allowed source: Soundbooks
            // also redirects EXPIRED signed URLs to this notice. Re-resolve its
            // page once before trying another narration-compatible source.
            if (AudioNoticePolicy.causedByNotice(error)) {
                val originalUrl = currentTrack?.url?.toHttpUrlOrNull()
                if (originalUrl != null && !AudioNoticePolicy.isBlockedAudio(originalUrl) &&
                    healAttemptsForChapter < StreamHealPolicy.MAX_HEAL_ATTEMPTS &&
                    fallbackAttemptsForChapter == 0 && streamUrlHealer != null &&
                    isNetworkStream(currentTrack)
                ) {
                    attemptSelfHeal(responseCode, error.errorCodeName, blockedNotice = true)
                    return
                }
                if (PlaybackFallbackPolicy.shouldAttempt(responseCode, fallbackAttemptsForChapter, blockedNotice = true) &&
                    chapterFallback != null && isNetworkStream(currentTrack)
                ) {
                    attemptPlaybackFallback(responseCode, AudioNoticePolicy.ERROR_CODE)
                } else {
                    reportPrimaryFailure(responseCode, AudioNoticePolicy.ERROR_CODE)
                }
                return
            }
            // #528 — a refused substituted body heals on the same budget as a
            // moved file: the page's fresh URL is the remedy, and the same
            // intermittent CDN usually answers the next request honestly.
            val substituted = StreamHealPolicy.isSubstituted(error)
            // Spec-32 T4 (#234): a 404/403 on a network stream heals — the
            // source page is re-fetched once and the chapter re-prepares
            // with the fresh URL (no heal loops: the budget is one retry per
            // user-initiated chapter prepare). Everything else keeps the
            // honest immediate failure.
            if (StreamHealPolicy.shouldHeal(responseCode, healAttemptsForChapter, substituted) &&
                streamUrlHealer != null &&
                isNetworkStream(currentTrack)
            ) {
                attemptSelfHeal(responseCode, error.errorCodeName)
                return
            }
            // #504: a proven-remote 403/404 the heal did not (or could not)
            // fix falls back — the SAME chapter from a direct source of the
            // SAME narration swaps in automatically, once per chapter
            // prepare. Anything unproven (timeouts, decoder, offline — no
            // status code) keeps the honest path below: the fallback must
            // never mask a local bug (the #479 answer without doing #479).
            if (PlaybackFallbackPolicy.shouldAttempt(responseCode, fallbackAttemptsForChapter) &&
                chapterFallback != null &&
                isNetworkStream(currentTrack)
            ) {
                attemptPlaybackFallback(responseCode, error.errorCodeName)
                return
            }
            reportPrimaryFailure(responseCode, error.errorCodeName)
        }
    }

    private fun confirmLocalDocumentFailure(error: PlaybackException, url: String) {
        val requestId = prepareRequestId
        val bookId = _playerState.value.currentBook?.id
        val chapterIndex = _playerState.value.currentChapterIndex
        val trackId = currentTrack?.id
        scope.launch {
            val readable = probeLocalDocument(url)
            withContext(Dispatchers.Main) {
                if (requestId != prepareRequestId ||
                    _playerState.value.currentBook?.id != bookId ||
                    _playerState.value.currentChapterIndex != chapterIndex ||
                    currentTrack?.id != trackId
                ) return@withContext
                if (readable) {
                    reportPrimaryFailure(StreamHealPolicy.responseCodeOf(error), error.errorCodeName)
                } else {
                    reportLocalAccessUnavailable()
                }
            }
        }
    }

    /** Off-main, read-only open of a SAF document; a failing provider means unreadable. */
    private suspend fun probeLocalDocument(url: String): Boolean = withContext(ioDispatcher) {
        try {
            localDocumentReadable?.invoke(url) ?: run {
                context.contentResolver.openInputStream(Uri.parse(url))?.use { true } ?: false
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            false
        }
    }

    /**
     * #2062 — the local import's only document is unreadable. Keep the exact
     * book/chapter/position and let the player render the shared recovery
     * actions; no dead-URI retry and no silent switch to another narration.
     */
    fun reportLocalAccessUnavailable() {
        reportPlaybackFailure(
            errorCodeName = "LOCAL_ACCESS_UNAVAILABLE",
            detail = context.getString(R.string.book_detail_local_access_unavailable),
            kind = PlaybackErrorKind.LOCAL_ACCESS
        )
    }

    /**
     * #504 — the honest tail of [onPlayerError] shared by the direct path
     * and the fallback miss: a 404/403 with a spent heal budget is the
     * «book unavailable» state, anything else keeps the generic
     * primary-stream message.
     */
    private fun reportPrimaryFailure(responseCode: Int?, errorCodeName: String) {
        if (errorCodeName == AudioNoticePolicy.ERROR_CODE) {
            reportPlaybackFailure(
                errorCodeName = errorCodeName,
                detail = context.getString(R.string.a11y_player_error_audio_notice),
                kind = PlaybackErrorKind.UNAVAILABLE
            )
            return
        }
        // Spec-32 T4 (#234): a 404/403 that already spent the heal budget
        // is the honest «book unavailable» state — the file moved, was
        // retried once with a fresh URL, and is still dead. Any other
        // status keeps the generic primary-stream message.
        if (StreamHealPolicy.budgetExhausted(responseCode, healAttemptsForChapter)) {
            reportHealFailed()
            return
        }
        // Issue #381: Ukrainian-first wording (string resource) + the
        // TRANSIENT category — this failure may recover on a retry.
        val errorMessage = context.getString(R.string.a11y_player_error_stream)
        _playerState.value = _playerState.value.copy(
            lastErrorMsg = errorMessage,
            errorKind = PlaybackErrorKind.TRANSIENT
        )
        reportPlaybackFailure(
            errorCodeName = errorCodeName,
            detail = errorMessage,
            kind = PlaybackErrorKind.TRANSIENT
        )
    }

    /**
     * Spec-32 T4 (#234): the honest end state of a heal — one re-fetch was
     * spent and the file is still dead. [reportPlaybackFailure] carries the
     * message into [PlayerState.lastErrorMsg] and the failure ledger.
     */
    private fun reportHealFailed() {
        reportPlaybackFailure(
            errorCodeName = "STREAM_HEAL_FAILED",
            detail = healFailedDetail(),
            kind = PlaybackErrorKind.UNAVAILABLE
        )
    }

    /**
     * #471 (spec #462, Implementation Decision 8) — the honest terminal
     * state of a bounded diagnostic retry: the local copy is gone, the
     * re-resolve chain found nothing (or the memo blocked a further attempt —
     * ADR-0019). Listener-facing Play uses the automatic browser/search door;
     * this remains for diagnostic callers. No fabricated retry and no
     * substitute audio (the CR-002 contract stands).
     */
    fun reportRetryUnavailable() {
        reportPlaybackFailure(
            errorCodeName = "SMART_RETRY_UNAVAILABLE",
            detail = unavailableBookDetail(),
            kind = PlaybackErrorKind.UNAVAILABLE
        )
    }

    /**
     * Listener-facing recovery state: keep the exact book/chapter/position,
     * remove the technical failure copy, and let the player show its ordinary
     * bounded loading indicator while the ViewModel resolves the next route.
     */
    fun beginAutomaticRecovery() {
        prepareTimeoutJob?.cancel()
        _playerState.value = _playerState.value.copy(
            isPlaying = false,
            isBuffering = true,
            audioEngineMode = "Recovering playback",
            lastErrorMsg = "",
            errorKind = PlaybackErrorKind.NONE
        )
    }

    /**
     * Clears a failure owned by the previous session before a newly resolved
     * Play attempt is armed. Unlike [beginAutomaticRecovery], this is not a
     * loading state: source resolution is still owned by the ViewModel.
     */
    fun clearPlaybackFailureForNewAttempt() {
        _playerState.value = _playerState.value.copy(
            lastErrorMsg = "",
            errorKind = PlaybackErrorKind.NONE
        )
    }

    /**
     * Spec-32 T4 (#234): whether a stream failure qualifies for self-healing.
     * Mirrors [buildMediaItem]'s source decision exactly: a track plays
     * locally while its address is local ([SmartRetryPolicy.localAddressReady] —
     * a real file, or the SAF document URI of a by-reference import); only a
     * non-local track streams, and THAT stream may heal. Pure local playback
     * never re-fetches a page.
     */
    private fun isNetworkStream(track: SourceTrackEntity?): Boolean {
        if (track == null) return false
        val playsLocally = SmartRetryPolicy.localAddressReady(track.localFilePath, track.url)
        return !playsLocally && track.url?.startsWith("http", ignoreCase = true) == true
    }

    /**
     * Spec-32 T4 (#234): re-resolves the failed chapter's source page through
     * the healer seam and re-prepares ONCE with the fresh URL. Runs off the
     * player thread (the re-fetch is a suspend network call). A heal that
     * yields nothing tries the bounded compatible-source fallback before
     * surfacing the unavailable state.
     */
    private fun attemptSelfHeal(responseCode: Int?, errorCodeName: String, blockedNotice: Boolean = false) {
        val requestId = prepareRequestId
        val state = _playerState.value
        val failedUrl = currentTrack?.url
        val bookId = state.currentBook?.id
        val chapterIndex = state.currentChapterIndex
        fun failed() {
            if (blockedNotice) {
                if (chapterFallback != null &&
                    PlaybackFallbackPolicy.shouldAttempt(null, fallbackAttemptsForChapter, blockedNotice = true)
                ) {
                    attemptPlaybackFallback(null, AudioNoticePolicy.ERROR_CODE)
                } else {
                    reportPrimaryFailure(null, AudioNoticePolicy.ERROR_CODE)
                }
            } else if (chapterFallback != null &&
                PlaybackFallbackPolicy.shouldAttempt(responseCode, fallbackAttemptsForChapter) &&
                isNetworkStream(currentTrack)
            ) {
                attemptPlaybackFallback(responseCode, errorCodeName)
            } else {
                reportHealFailed()
            }
        }
        if (failedUrl == null || bookId == null || streamUrlHealer == null) {
            failed()
            return
        }
        healAttemptsForChapter++
        _playerState.value = state.copy(
            isBuffering = true,
            lastErrorMsg = "",
            errorKind = PlaybackErrorKind.NONE
        )
        scope.launch {
            if (requestId != prepareRequestId) return@launch
            // Spec 2026-08-26: a YouTube track's persisted URL never changes —
            // the watch URL IS the identity, and the heal IS the
            // re-resolution (a fresh signed stream URL). The page re-fetch
            // would yield the same watch URL and be refused above, so the
            // re-prepare goes straight to the resolver; the heal budget stays
            // spent, so a broken extraction cannot loop.
            if (YouTubeTracks.isYouTubeWatchUrl(failedUrl)) {
                prepareChapter(
                    chapterIndex,
                    startPositionMs = _playerState.value.currentPositionMs,
                    autoPlay = shouldAutoPlay,
                    resetHealBudget = false
                )
                return@launch
            }
            // Fail-open: a dead page contributes nothing — the honest
            // failure stays, exactly one retry was spent.
            val freshUrl = try {
                withTimeoutOrNull(45_000L) {
                    streamUrlHealer.invoke(bookId, chapterIndex, failedUrl)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
            if (requestId != prepareRequestId) return@launch
            val freshHttpUrl = freshUrl?.toHttpUrlOrNull()
            if (freshHttpUrl == null || freshUrl == failedUrl || AudioNoticePolicy.isBlockedAudio(freshHttpUrl)) {
                failed()
                return@launch
            }
            // #701 (US45) — the heal really produced a remedy, so the
            // «Відновлювач» fact is captured HERE: further down the re-prepare
            // may still fail, but the mechanism itself did its job, and this is
            // the last point that can tell the two apart.
            onStreamHealed?.invoke()
            // ADR-0007: swap the physical track's URL (the pairing the next
            // prepare resolves chapter → track by), then re-prepare the same
            // chapter from the last known position. The budget stays spent so
            // a dead fresh URL cannot loop.
            playableChapters = playableChapters.mapIndexed { index, pair ->
                if (index == chapterIndex && pair.track?.url == failedUrl) {
                    pair.copy(track = pair.track!!.copy(url = freshUrl))
                } else {
                    pair
                }
            }
            prepareChapter(
                chapterIndex,
                startPositionMs = _playerState.value.currentPositionMs,
                autoPlay = shouldAutoPlay,
                resetHealBudget = false
            )
        }
    }

    /**
     * #504 — swaps in the SAME chapter from a direct source of the SAME
     * narration after a proven-remote 403/404, then re-prepares the same
     * chapter from the last known position. Runs off the player thread (the
     * sibling lookup is a suspend catalog call). ADR-0007: only the physical
     * locator swaps — the book, the chapter list and the index stay put, so
     * Listening State never forks; the pairing also carries the new
     * [PlayerState.currentSourceId] for headers/cookies. The budget stays
     * spent and the re-prepare passes FALSE, so a dead fallback URL falls
     * through to [reportPrimaryFailure] instead of looping. A miss (no
     * verified sibling) reports the honest failure with the ORIGINAL code.
     */
    private fun attemptPlaybackFallback(responseCode: Int?, errorCodeName: String) {
        val requestId = prepareRequestId
        val state = _playerState.value
        val book = state.currentBook
        val chapterIndex = state.currentChapterIndex
        val chapterCount = state.chapters.size
        val fallback = chapterFallback
        val failedTrack = currentTrack
        if (book == null || fallback == null || failedTrack == null) {
            reportPrimaryFailure(responseCode, errorCodeName)
            return
        }
        val failedSourceId = playableChapters.getOrNull(chapterIndex)?.sourceId
            ?: sourceIdForUrl(book.sourceUrl)
        fallbackAttemptsForChapter++
        _playerState.value = state.copy(
            isBuffering = true,
            lastErrorMsg = "",
            errorKind = PlaybackErrorKind.NONE
        )
        scope.launch {
            if (requestId != prepareRequestId) return@launch
            val candidate = try {
                withTimeoutOrNull(15_000L) {
                    fallback.invoke(book, chapterCount, chapterIndex, failedSourceId)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
            if (requestId != prepareRequestId) return@launch
            if (candidate == null) {
                reportPrimaryFailure(responseCode, errorCodeName)
                return@launch
            }
            val candidateDurations = candidate.chapterDurationsSeconds
            if (candidateDurations != null && !PlaybackFallbackPolicy.sameChapterBoundaries(
                    state.chapters.map { it.durationSeconds }, candidateDurations)) {
                reportPlaybackFailure(
                    errorCodeName = "FALLBACK_CHAPTER_STRUCTURE_MISMATCH",
                    detail = unavailableBookDetail(),
                    kind = PlaybackErrorKind.UNAVAILABLE
                )
                return@launch
            }
            // A signed fallback trail: code, both source ids, chapter. A
            // masked local bug would still show up here with its real code.
            playbackEventLog.record(
                "FALLBACK $responseCode $failedSourceId -> ${candidate.sourceId} ch$chapterIndex"
            )
            Log.w(
                "AudioPlayer",
                "Playback fallback: ch$chapterIndex ${failedTrack.url} -> ${candidate.url} (${candidate.sourceId})"
            )
            playableChapters = playableChapters.mapIndexed { index, pair ->
                if (index == chapterIndex && pair.track?.url == failedTrack.url) {
                    pair.copy(
                        track = pair.track!!.copy(
                            url = candidate.url,
                            localFilePath = candidate.localFilePath,
                        ),
                        sourceId = candidate.sourceId,
                    )
                } else {
                    pair
                }
            }
            prepareChapter(
                chapterIndex,
                startPositionMs = _playerState.value.currentPositionMs,
                autoPlay = shouldAutoPlay,
                resetHealBudget = false
            )
        }
    }

    fun loadAndPlayBook(
        book: AudiobookEntity,
        chapters: List<ChapterEntity>,
        playable: List<SourceCatalog.PlayableChapter> = emptyList(),
        initialChapterIndex: Int = 0,
        initialPositionSeconds: Long = 0L,
        autoPlay: Boolean = true,
        // #40 decision 1: the book page's «Почати спочатку» asks for a
        // deterministic re-listen — reset to chapter 0 / position 0 and log
        // RELISTEN even when the stored end position alone would not trip the
        // position-based rule (e.g. a multi-chapter book whose saved position
        // is the last chapter's in-chapter seconds, below the book total).
        forceRelisten: Boolean = false,
        initialChapterId: String? = null,
        expectedChapterStructureVersion: Long? = null,
        // #1722 — the 4read session cookie resolved on IO by the caller. The
        // immediate prepare consumes it; null keeps the cached value.
        cookieHeader: String? = null,
        resumePausedAtEpochMs: Long? = null,
        catalogInstall: Any? = null
    ) {
        val request = ++structureReloadSequence
        if (expectedChapterStructureVersion != null &&
            expectedChapterStructureVersion != chapterStructureVersion(book.id)) {
            reloadAfterStructureChange(book, request)
            return
        }
        checkpointBeforeBookSwitch(book.id)
        resetActualCastReceiverEvidence()
        loadRequestSequence++
        currentCatalogInstall = catalogInstall
        val requestedChapterId = initialChapterId ?: chapters.getOrNull(initialChapterIndex)?.id
        val loadPlayable = applyCommittedChapterOrder(book.id, playable.ifEmpty {
            chapters.map { SourceCatalog.PlayableChapter(chapter = it, track = null) }
        })
        val loadChapters = loadPlayable.map { it.chapter }
        // 2026-08-26 device bug («грає попередня книга»): a book whose
        // chapters never resolved — the source page carries no playerjs audio
        // at all — must never reach the engine. The old code faked a
        // 1000 ms duration («00:01/00:01»), swapped currentBook under a still-
        // loaded previous item, and prepareChapter silently returned, so the
        // user heard the previous book while the screen showed the new one.
        // ADR-0019's honest failure applies BEFORE any prepare: stop the
        // engine, surface the unavailable state, record nothing.
        if (loadChapters.isEmpty()) {
            releaseAudioEffects()
            audioEffectsEditionId = null
            _playerState.value = _playerState.value.copy(audioEffects = EditionAudioEffects())
            stopEngineForUnavailableBook(book)
            return
        }
        // ADR-0007: keep the chapter→track pairing for prepare/build; the
        // display list stays the logical chapters.
        replacePlayableQueue(book.id, loadPlayable)
        var chapterIdx = loadChapters.indexOfFirst { it.id == requestedChapterId }
            .takeIf { it >= 0 } ?: initialChapterIndex.coerceIn(0, (loadChapters.size - 1).coerceAtLeast(0))
        var positionSeconds = initialPositionSeconds
        // Spec-16 T4: starting playback of a finished book is a re-listen — it
        // resets to the beginning (chapter 0, position 0) and logs RELISTEN
        // instead of RESUME. Completion is derived from the position in the
        // BOOK, through the very rule the library card uses
        // ([com.slukhayka.audiobooks.data.listening.startsAtBookEnd] →
        // isBookFinished, AC4): only a start at/after the very end of a book
        // whose total is KNOWN triggers it, so explicit chapter or bookmark
        // navigation (which never asks to start at the end) is untouched.
        // #1187 — the old rule compared the in-chapter position with the sum of
        // the loaded chapters, which for a local book was only the chapters
        // already listened to: 60 s into the third chapter of a book whose one
        // played chapter is 45 s read as "past the end" and reset a book that
        // was two thirds unheard.
        val relisten = forceRelisten || (autoPlay && startsAtBookEnd(
            chapters = loadChapters,
            chapterIndex = chapterIdx,
            positionSeconds = positionSeconds,
            bookTotalDurationSeconds = book.totalDurationSeconds
        ))
        if (relisten) {
            chapterIdx = 0
            positionSeconds = 0L
        } else if (resumePausedAtEpochMs != null) {
            positionSeconds = SmartRewind.rewoundPositionMs(
                positionSeconds * 1000L, now() - resumePausedAtEpochMs
            ) / 1000L
        }
        // ADR-0007: no source-switch detection — listening identity is the
        // Edition, not the source that happens to play it. (The old code
        // recorded a SOURCE_SWITCH transition here.)
        lastLoadedBookId = book.id
        // A fresh paused load must cancel the previous engine's play request.
        if (!autoPlay) {
            try { mediaPlayer?.pause() } catch (e: Exception) {
                Log.e("AudioPlayer", "Error pausing before load", e)
            }
        }
        releaseAudioEffects()
        // Source switches keep the Edition; another voice/language has another id.
        val editionIds = loadChapters.map { it.editionId?.takeIf(String::isNotBlank) }.distinct()
        audioEffectsEditionId = when {
            editionIds.size == 1 && editionIds.single() != null -> editionIds.single()
            // Legacy chapters have no proven shared rendition: keep the choice book-local.
            editionIds == listOf(null) -> com.slukhayka.audiobooks.data.EditionId.forBook("", book.id, book.narrator)
            else -> null // Mixed known/unknown or distinct Editions cannot share preferences.
        }
        val editionEffects = audioEffectsEditionId?.let(playbackSettings::audioEffects) ?: EditionAudioEffects()
        _playerState.value = _playerState.value.copy(
            audioEffects = editionEffects,
            appliedAudioEffects = AppliedAudioEffects(),
            isPlaying = false,
            currentBook = book,
            chapters = loadChapters,
            currentChapterIndex = chapterIdx,
            currentPositionMs = positionSeconds * 1000L,
            durationMs = if (loadChapters.isNotEmpty()) loadChapters[chapterIdx].durationSeconds * 1000L else 1000L,
            isOfflineMode = book.isDownloaded,
            // Per-book speed memory (wayfinder #26): the book's own speed if it
            // has one, otherwise the global default. Applied to the engine once
            // the chapter reaches READY.
            playbackSpeed = book.preferredSpeed ?: playbackSettings.defaultSpeed,
            canUndoSeek = false,
            undoFromPositionMs = 0L,
            castSessionOutcome = null
        )
        applyAudioEffects()
        // A restart may prepare the book before playback actually begins.
        pausedAtEpochMs = null
        pendingRewind = if (!isCasting && resumePausedAtEpochMs != null &&
            !relisten && positionSeconds != initialPositionSeconds
        ) {
            PendingRewind(
                book.id, loadRequestSequence, resumePausedAtEpochMs,
                positionSeconds * 1000L, initialPositionSeconds * 1000L,
                loadChapters.getOrNull(chapterIdx)?.id, prepareRequestId
            )
        } else null
        if (pendingRewind == null) persistPausedAt(null)
        // A fresh load starts a new listening cycle: the sleep timer belongs to
        // the previous listening session and does not follow the new book.
        sleepTimerModule.clear()
        // A fresh load starts a new listening cycle: completion resets, chapter
        // history resets, and — when autoplaying — the resume + segment begin.
        completionLogged = false
        lastPreparedChapterIndex = null
        seekHistory.clear()
        if (relisten) {
            playbackSegmentStartMs = now()
            recordPlaybackEvent(PlaybackEventKind.RELISTEN, positionSeconds = 0L)
        } else if (autoPlay) {
            playbackSegmentStartMs = now()
            recordPlaybackEvent(PlaybackEventKind.RESUME, positionSeconds = positionSeconds)
        }

        // Spec-16 T3: a persisted undo candidate from a previous process is
        // restored when the listener is still where the jump landed — the
        // «Повернутися» offer survives a restart. Seeded asynchronously from
        // the event log; skipped if the session already recorded a newer jump
        // (latest candidate wins) or the candidate is stale or far away. The
        // position used is the post-relisten one (0), so a finished book's
        // stale candidate never re-offers.
        scope.launch(ioDispatcher) {
            val anchor = listeningState.lastAnchoredUndoCandidate(book.id) ?: return@launch
            withContext(Dispatchers.Main.immediate) {
                val state = _playerState.value
                val candidate = anchor.event
                val index = state.chapters.indexOfFirst { it.id == anchor.chapterId }
                if (state.currentBook?.id == book.id && index == state.currentChapterIndex && index >= 0 &&
                    !seekHistory.canUndo() &&
                    !PlaybackEventPolicy.isStaleUndoCandidate(candidate, now()) &&
                    PlaybackEventPolicy.isAtUndoPosition(candidate, state.currentPositionMs / 1000L)
                ) {
                    val from = candidate.fromPositionSeconds ?: return@withContext
                    seekHistory.restore(SeekJump(from * 1000L, candidate.positionSeconds * 1000L, index))
                    _playerState.value = state.copy(canUndoSeek = true, undoFromPositionMs = from * 1000L)
                }
            }
        }

        prepareChapter(
            chapterIdx,
            positionSeconds * 1000L,
            autoPlay,
            cookieHeader = cookieHeader
        )
    }

    /**
     * The honest terminal state of a book with NO chapters (ADR-0019 applied
     * before any prepare): the source never served a playable track — the page
     * carries no playerjs audio at all — so nothing may play and nothing is
     * fabricated.
     *
     * Root cause of the 2026-08-26 device bug («грає попередня книга»):
     * opening such a book used to swap [PlayerState.currentBook] while the
     * engine kept the previously loaded chapter, faked `durationMs = 1000`
     * («00:01/00:01») and silently returned from [prepareChapter] — the user
     * heard the previous book while the screen showed the new one, and a
     * phantom 1 s progress row got persisted.
     *
     * Stops the engine (the same stop path as [stopAndClear], minus the full
     * state reset) so the screen keeps showing THIS book with the
     * [unavailableBookDetail] state ([PlaybackErrorKind.UNAVAILABLE]); the UI
     * consumes it to start the one bounded recovery pass armed by Play.
     */
    private fun stopEngineForUnavailableBook(book: AudiobookEntity) {
        stopActualListening()
        prepareRequestId++
        // Only the countdown stops here: the error screen keeps its timer state.
        sleepTimerModule.cancel()
        prepareTimeoutJob?.cancel()
        mediaPlayer?.let { mp ->
            try {
                mp.pause()
                mp.stop()
            } catch (e: Exception) {
                Log.e("AudioPlayer", "Error stopping player", e)
            }
        }
        currentChapter = null
        currentTrack = null
        replacePlayableQueue(book.id, emptyList())
        shouldAutoPlay = false
        pendingResumeSeekMs = -1L
        // A stopped engine ends the listening cycle: the next load starts a
        // fresh trail (the same session fields [stopAndClear] resets).
        playbackSegmentStartMs = null
        lastPreparedChapterIndex = null
        completionLogged = false
        lastLoadedBookId = null
        _playerState.value = _playerState.value.copy(
            currentBook = book,
            chapters = emptyList(),
            currentChapterIndex = 0,
            currentPositionMs = 0L,
            durationMs = 0L,
            isPlaying = false,
            isBuffering = false,
            currentStreamUrl = "",
            lastErrorMsg = unavailableBookDetail(),
            // Issue #381: typed permanent state; listener-facing recovery
            // consumes it without exposing the raw failure in the player.
            errorKind = PlaybackErrorKind.UNAVAILABLE
        )
    }

    // A speculative reload can fail while the current engine continues playing.
    private var structureReloadSequence = 0L
    private var loadRequestSequence = 0L
    private var currentCatalogInstall: Any? = null
    internal fun captureRetryOwnership(): () -> Boolean {
        val load = loadRequestSequence
        val prepare = prepareRequestId
        return { load == loadRequestSequence && prepare == prepareRequestId }
    }

    internal fun ownsPlayback(event: PlaybackStarted): Boolean =
        event.load == loadRequestSequence && event.bookId == _playerState.value.currentBook?.id &&
            event.sourceId == currentTrack?.sourceId.orEmpty()

    private fun reloadAfterStructureChange(book: AudiobookEntity, request: Long) {
        scope.launch(ioDispatcher) {
            try {
                val version = chapterStructureVersion(book.id)
                val freshBook = if (bookFetcher != null) bookFetcher.invoke(book.id) ?: return@launch else book
                val freshPlayable = chapterFetcher(book.id)
                withContext(Dispatchers.Main.immediate) {
                    if (request != structureReloadSequence) return@withContext
                    // The later repair invalidated both the old locator and the
                    // old position. Install its fresh structure at the beginning,
                    // paused, exactly as the active-book repair callback does.
                    loadAndPlayBook(
                        book = freshBook,
                        chapters = freshPlayable.map { it.chapter },
                        playable = freshPlayable,
                        autoPlay = false,
                        expectedChapterStructureVersion = version
                    )
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Log.e("AudioPlayer", "Could not reload repaired chapter structure", error)
                withContext(Dispatchers.Main.immediate) {
                    if (request == structureReloadSequence) {
                        checkpointBeforeBookSwitch(book.id)
                        resetActualCastReceiverEvidence()
                        stopEngineForUnavailableBook(book)
                    }
                }
            }
        }
    }

    @Volatile
    private var prepareRequestId = 0L
    private data class ManualProgressCheckpoint(val requestId: Long, val chapterIndex: Int)
    private var pendingManualProgressCheckpoint: ManualProgressCheckpoint? = null

    // A pending Play may still hold a queue resolved before the database commit.
    // Keep the last saved stable ids so both sides of that race use the same order.
    private val committedChapterOrders = mutableMapOf<String, List<String>>()

    private fun applyCommittedChapterOrder(bookId: String, playable: List<SourceCatalog.PlayableChapter>): List<SourceCatalog.PlayableChapter> {
        val ids = committedChapterOrders[bookId] ?: return playable
        val byId = playable.associateBy { it.chapter.id }
        if (!byId.keys.containsAll(ids)) {
            committedChapterOrders.remove(bookId)
            return playable
        }
        val known = ids.toSet()
        return (ids + playable.map { it.chapter.id }.filter { it !in known }).mapIndexed { index, id ->
            val item = byId.getValue(id)
            item.copy(chapter = item.chapter.copy(chapterIndex = index), track = item.track?.copy(trackIndex = index))
        }
    }

    /** Confirmed topology replacement invalidates even reused deterministic Chapter IDs. */
    private val chapterStructureVersions = java.util.concurrent.ConcurrentHashMap<String, Long>()

    /** Captured before IO resolves a queue; committed repairs invalidate older reads. */
    fun chapterStructureVersion(bookId: String): Long = chapterStructureVersions[bookId] ?: 0L

    fun clearCommittedChapterOrder(bookId: String) {
        committedChapterOrders.remove(bookId)
        chapterStructureVersions[bookId] = chapterStructureVersion(bookId) + 1L
    }

    /** Called on Main after the Room commit, even when another book is playing. */
    fun commitChapterOrder(bookId: String, chapterIds: List<String>) {
        committedChapterOrders[bookId] = chapterIds.toList()
        if (_playerState.value.currentBook?.id == bookId) {
            updateChapterOrder(bookId, applyCommittedChapterOrder(bookId, playableChapters))
        }
    }

    /** Rebuilds the queue around the same stable Chapter, preserving time and timer. */
    private fun updateChapterOrder(bookId: String, playable: List<SourceCatalog.PlayableChapter>) {
        committedChapterOrders[bookId] = playable.map { it.chapter.id }
        val state = _playerState.value
        if (state.currentBook?.id != bookId) return
        val currentId = state.chapters.getOrNull(state.currentChapterIndex)?.id ?: return
        val index = playable.indexOfFirst { it.chapter.id == currentId }
        if (index < 0) return
        val previousIds = state.chapters.map { it.id }
        seekHistory.lastJump?.let { jump ->
            val chapterId = previousIds.getOrNull(jump.chapterIndex)
            val newIndex = playable.indexOfFirst { it.chapter.id == chapterId }
            if (newIndex >= 0) seekHistory.restore(jump.copy(chapterIndex = newIndex)) else seekHistory.clear()
        }
        // Retain per-chapter fallback choices already installed in this session.
        val installed = playableChapters.associateBy { it.chapter.id }
        val next = playable.map { fresh ->
            val old = installed[fresh.chapter.id]
            if (old?.sourceId != null && old.sourceId != fresh.sourceId) {
                old.copy(chapter = fresh.chapter, track = old.track?.copy(trackIndex = fresh.chapter.chapterIndex))
            } else fresh
        }
        replacePlayableQueue(bookId, next)
        _playerState.value = state.copy(chapters = playable.map { it.chapter }, currentChapterIndex = index)
        lastPreparedChapterIndex = index
        prepareChapter(index, state.currentPositionMs, state.isPlaying, resetHealBudget = false)
        val jump = seekHistory.lastJump
        _playerState.value = _playerState.value.copy(canUndoSeek = jump != null, undoFromPositionMs = jump?.fromPositionMs ?: 0L)
    }

    /**
     * #1722 — refreshes the cached stream cookie off the main thread. Fire and
     * forget: the current prepare consumes the value its caller resolved (or
     * the last refresh), and the next prepare sees the fresh session value.
     */
    private fun refreshCookieInBackground() {
        val refresh = refreshCookie ?: return
        scope.launch(ioDispatcher) {
            try {
                refresh()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // Keep the previous value; playback degrades honestly.
            }
        }
    }

    fun prepareChapter(
        chapterIndex: Int,
        startPositionMs: Long = 0L,
        autoPlay: Boolean = true,
        // Spec-32 T4 (#234): every user-initiated prepare resets the heal
        // budget; the self-heal retry passes FALSE so a dead fresh URL cannot
        // re-heal in a loop within the same chapter prepare.
        resetHealBudget: Boolean = true,
        // #1722 — an already-resolved session cookie from the caller's IO
        // refresh. Null falls back to the cached value; neither path may call
        // CookieManager on the main thread.
        cookieHeader: String? = null,
        checkpointOnReady: Boolean = false
    ) {
        val chapters = _playerState.value.chapters
        if (chapters.isEmpty() || chapterIndex !in chapters.indices) return
        actualCastTerminal = null
        stopActualListening()
        val requestId = ++prepareRequestId
        pendingRewind?.let { pending ->
            if (pending.bookId == _playerState.value.currentBook?.id && pending.load == loadRequestSequence) {
                val chapterId = _playerState.value.chapters.getOrNull(chapterIndex)?.id
                pendingRewind = if (pending.chapterId == chapterId)
                    pending.copy(prepare = requestId, seekLanded = false, lastActiveSampleMs = null)
                else pending.copy(chapterId = chapterId, prepare = requestId, targetMs = startPositionMs,
                    fromMs = startPositionMs, checkpointConfirmed = false, seekLanded = false, lastActiveSampleMs = null)
            }
        }
        pendingManualProgressCheckpoint = if (checkpointOnReady) ManualProgressCheckpoint(requestId, chapterIndex) else null
        if (resetHealBudget) {
            healAttemptsForChapter = 0
            fallbackAttemptsForChapter = 0
        }

        // Spec-16 T2: a deliberate chapter change (next/previous/select or the
        // auto-advance after a chapter ends) is a discrete transition. The
        // initial load and re-prepares of the same chapter are not — the load
        // records a RESUME instead.
        val previousIndex = lastPreparedChapterIndex
        lastPreparedChapterIndex = chapterIndex
        if (previousIndex != null && previousIndex != chapterIndex) {
            recordPlaybackEvent(
                kind = PlaybackEventKind.CHAPTER_CHANGE,
                chapterIndex = chapterIndex,
                positionSeconds = startPositionMs / 1000L
            )
        }

        val chapter = chapters[chapterIndex]
        val durationMs = chapter.durationSeconds * 1000L
        val queued = playableChapters.getOrNull(chapterIndex)
        // #2062 — a local copy that arrived after loadAndPlayBook (auto or
        // manual download) is published by OfflineDownloads; pick it up at
        // this resolution boundary so next/seek/auto-advance never sends the
        // stale remote URL to the engine. Resolve locally without rewriting
        // the load-time queue: a later removal invalidates the hint (or the
        // already-local snapshot) and the next prepare must drop that path.
        val track = queued?.track?.let { queuedTrack ->
            val bookId = _playerState.value.currentBook?.id
            val freshPath = bookId?.let { LocalCopyFreshness.pathFor(it, queuedTrack.id) }
            when {
                freshPath != null -> {
                    if (SmartRetryPolicy.localFileReady(freshPath)) {
                        if (queuedTrack.localFilePath != freshPath || !queuedTrack.isDownloaded) {
                            queuedTrack.copy(localFilePath = freshPath, isDownloaded = true)
                        } else {
                            queuedTrack
                        }
                    } else {
                        queuedTrack.copy(localFilePath = null, isDownloaded = false)
                    }
                }
                bookId != null && LocalCopyFreshness.isInvalidated(bookId, queuedTrack.id) -> {
                    if (queuedTrack.localFilePath != null || queuedTrack.isDownloaded) {
                        queuedTrack.copy(localFilePath = null, isDownloaded = false)
                    } else {
                        queuedTrack
                    }
                }
                else -> queuedTrack
            }
        }
        val chapterSourceId = queued?.sourceId
            ?: sourceIdForUrl(_playerState.value.currentBook?.sourceUrl.orEmpty())

        // #1722 — only 4read's audio hosts receive the session cookie; keep
        // the cache warm for the NEXT prepare. The read is a Binder call, so it
        // runs on IO; this prepare only consumes the already-resolved value.
        if (chapterSourceId == "4read") refreshCookieInBackground()

        currentChapter = chapter
        currentTrack = track
        shouldAutoPlay = autoPlay || _playerState.value.isPlaying

        _playerState.value = _playerState.value.copy(
            currentChapterIndex = chapterIndex,
            currentPositionMs = startPositionMs,
            durationMs = durationMs,
            isBuffering = true,
            currentStreamUrl = track?.url.orEmpty(),
            currentSourceId = chapterSourceId,
            lastErrorMsg = "",
            errorKind = PlaybackErrorKind.NONE,
            // #1752: a fresh prepare owns playback again; the hand-back method
            // writes its outcome after this reset.
            castSessionOutcome = null,
            // A chapter switch is deliberate — the seek history is cleared.
            canUndoSeek = false,
            undoFromPositionMs = 0L
        )

        // #505 — a chapter with no playable locator (no ready local copy
        // AND no remote URL) never reaches the engine: an empty URI loops
        // ExoPlayer on FILE_NOT_FOUND. Publish an honest UNAVAILABLE state;
        // an explicit Play has already armed one bounded recovery pass.
        val hasLocal = SmartRetryPolicy.localAddressReady(track?.localFilePath, track?.url)
        if (track == null || (!hasLocal && track.url.isNullOrBlank())) {
            Log.w("AudioPlayer", "No playable locator for chapter $chapterIndex")
            reportPlaybackFailure(
                errorCodeName = "EMPTY_TRACK",
                detail = context.getString(R.string.a11y_player_error_book_unavailable),
                kind = PlaybackErrorKind.UNAVAILABLE
            )
            return
        }

        // Spec-22 T5: «до кінця розділу» follows manual chapter switches.
        _playerState.value.chapters.getOrNull(chapterIndex)?.let { chapter ->
            sleepTimerModule.onChapterSwitch(chapter.durationSeconds, startPositionMs)
        }

        // Arm the one-shot resume seek (see [pendingResumeSeekMs]): it is fired
        // by the READY listener exactly once and consumed, so a resume position
        // can never re-trigger a READY -> seek -> BUFFERING loop.
        pendingResumeSeekMs = startPositionMs.takeIf { it > 0 } ?: -1L

        prepareTimeoutJob?.cancel()
        armBufferingTimeout()

        if (autoPlay) {
            ensurePlaybackServiceStarted()
        }

        playbackMetrics.recordAttempt()
        playbackEventLog.record("PREPARE ch${chapterIndex} ${track?.url}")

        // ADR-0024 (#362): a chapter change while casting re-targets the
        // receiver's playlist item — same state bookkeeping above, remote
        // engine below.
        castEngineHook?.takeIf { it.isActive }?.let { hook ->
            hook.prepareChapter(chapterIndex, startPositionMs, autoPlay)
            return
        }

        try {
            // Spec-13 T2 — per-source stream headers: the playerjs CDN
            // (redirectto.cc) 403s without the owning source's Referer. The
            // manager's HTTP factory reads its default request properties when
            // it CREATES a data source, so setting them before setMediaItem
            // covers every request of this chapter; the next chapter re-sets
            // them (empty for sources that serve plain GETs).
            val headers = _playerState.value.currentBook
                ?.let {
                    headersFor(
                        chapterSourceId,
                        track?.url.orEmpty(),
                        cookieHeader ?: cookieProvider()
                    )
                }
                ?: emptyMap()
            httpDataSourceFactory.setDefaultRequestProperties(headers)
            lastAppliedStreamHeaders = headers

            // setMediaItem replaces the previous playlist entry and resets the
            // player to IDLE; prepare() re-enters BUFFERING -> READY.
            val mp = ensurePlayerCreated()
            val persistedUrl = track?.url.orEmpty()
            // Spec 2026-08-26: a YouTube watch URL resolves PER-USE — the
            // signed stream URL expires (~6h) and is never persisted. The
            // resolution is a network extraction, so it runs off the player
            // thread; isBuffering (set above) stays honest and the prepare
            // timeout armed above still bounds the wait.
            if (!hasLocal && YouTubeTracks.isYouTubeWatchUrl(persistedUrl)) {
                mp.pause()
                mp.stop()
                // Launch on the player's main scope; only the resolution
                // itself hops to IO — setMediaItem/prepare must stay on the
                // engine's application looper.
                scope.launch {
                    val resolved = withContext(ioDispatcher) {
                        runCatching { streamUrlResolver(persistedUrl) }
                            .onFailure { Log.w("AudioPlayer", "stream resolution failed for $persistedUrl", it) }
                            .getOrNull()
                    }
                    if (requestId != prepareRequestId) return@launch
                    if (resolved == null) {
                        reportPlaybackFailure(
                            errorCodeName = "RESOLVE_FAILED",
                            detail = context.getString(R.string.a11y_player_error_resolve_failed),
                            kind = PlaybackErrorKind.UNAVAILABLE
                        )
                        return@launch
                    }
                    try {
                        mp.setMediaItem(buildMediaItem(chapter, track, resolved))
                        mp.prepare()
                    } catch (e: Exception) {
                        Log.e("AudioPlayer", "Exception in prepareChapter (resolved stream)", e)
                        reportPrepareException(e)
                    }
                }
                return
            }
            mp.setMediaItem(buildMediaItem(chapter, track))
            mp.prepare()
        } catch (e: Exception) {
            prepareTimeoutJob?.cancel()
            Log.e("AudioPlayer", "Exception in prepareChapter", e)
            reportPrepareException(e)
        }
    }

    /** Bound every uninterrupted buffering episode, including post-READY seeks. */
    private fun armBufferingTimeout() {
        // Repeated BUFFERING notifications must not postpone the deadline.
        if (prepareTimeoutJob?.isActive == true) return
        prepareTimeoutJob = scope.launch {
            delay(PREPARE_TIMEOUT_MS)
            if (!_playerState.value.isBuffering || isCasting) return@launch
            Log.w("AudioPlayer", "Primary stream timeout")
            reportPlaybackFailure(
                errorCodeName = "PREPARE_TIMEOUT",
                detail = context.getString(
                    R.string.a11y_player_error_timeout, PREPARE_TIMEOUT_MS / 1000L
                ),
                kind = PlaybackErrorKind.TRANSIENT
            )
        }
    }

    /**
     * Issue #381: a generic [prepareChapter] exception surfaced honestly —
     * Ukrainian-first detail from a resource plus the exception class as the
     * technical hint. TRANSIENT: a later retry may well succeed.
     */
    private fun reportPrepareException(e: Exception) {
        reportPlaybackFailure(
            errorCodeName = e::class.java.simpleName,
            detail = context.getString(R.string.a11y_player_error_prepare_exception),
            kind = PlaybackErrorKind.TRANSIENT
        )
    }

    /**
     * Failed primary stream (PlaybackException OR 45s prepare timeout).
     *
     * Phase 2.5 hotfix (CR-002 / SF-003 / SF-005 / SF-006 in
     * docs/audits/2026-07-30-static-and-agents.md): the previous
     * implementation walked a hardcoded list of unrelated archive.org / GitHub
     * sample MP3s and silently played them as if they were the user-requested
     * chapter. Users heard time-machine / war-of-the-worlds audio while the
     * UI showed their selected book. That is the textbook "failure that looks
     * like success" and trips every reasonable trust assumption about media
     * playback.
     *
     * The contract: report the failure to PlayerState and let the UI decide
     * what to render. We do NOT synthesize audio from unrelated sources.
     *
     * Unlike the old code, the shared player is intentionally NOT released
     * here: the MediaSession in PlaybackService wraps it, and a subsequent
     * [play] re-prepares the same instance.
     */
    private fun reportPlaybackFailure(
        errorCodeName: String = "UNKNOWN",
        detail: String = "Цю главу зараз не вдалося відтворити. Спробуйте пізніше або інший розділ.",
        // Issue #381: typed category read by PlayerScreen instead of a
        // substring match on the human text.
        kind: PlaybackErrorKind = PlaybackErrorKind.TRANSIENT
    ) {
        stopActualListening()
        prepareTimeoutJob?.cancel()
        val state = _playerState.value
        prepareRequestId++
        pendingManualProgressCheckpoint = null
        shouldAutoPlay = false
        pendingResumeSeekMs = -1L
        mediaPlayer?.let { player ->
            runCatching { player.pause(); player.stop() }
        }
        castEngineHook?.takeIf { it.isActive }?.let { runCatching { it.pause() } }
        val failedUrl = currentTrack?.url ?: state.currentStreamUrl
        playbackMetrics.recordFailure(errorCodeName)
        playbackEventLog.record("FAIL $errorCodeName ${failedUrl}")
        _playerState.value = state.copy(
            isBuffering = false,
            isPlaying = false,
            currentStreamUrl = "",
            audioEngineMode = "Playback error",
            lastErrorMsg = detail,
            errorKind = kind
        )
        val chapter = currentChapter
        val bookId = state.currentBook?.id
        if (bookId != null && chapter != null) {
            scope.launch {
                try {
                    listeningState.recordPlaybackFailure(
                        bookId = bookId,
                        chapterIndex = chapter.chapterIndex,
                        errorCodeName = errorCodeName,
                        streamUrl = failedUrl,
                        audioEngineMode = "Playback error"
                    )
                } catch (e: Exception) {
                    // Observability must never break playback (wayfinder #52).
                    Log.w("AudioPlayer", "Failed to record playback failure", e)
                }
            }
        }
    }

    /**
     * MediaItem with book/chapter metadata so the system media notification
     * (and Android Auto / lock screen) shows a real title instead of a URL.
     */
    private fun buildMediaItem(
        chapter: ChapterEntity,
        track: SourceTrackEntity?,
        // Spec 2026-08-26: overrides the persisted track URL when the URL
        // needed per-use resolution (a resolved YouTube stream URL).
        resolvedStreamUrl: String? = null
    ): MediaItem {
        val book = _playerState.value.currentBook
        val metadata = MediaMetadata.Builder()
            .setTitle(chapter.title)
            .setArtist(book?.mediaSessionArtist())
            .setAlbumTitle(book?.title)
            .setArtworkUri(book?.coverImageUrl?.toUri())
            .build()
        // ADR-0007: playback resolves chapter → track one-to-one by index
        // (track.localFilePath ?: track.url — current behavior preserved
        // exactly). #471: the local-file verdict is the one shared decision
        // ([SmartRetryPolicy.localFileReady]) — the local downloaded copy
        // wins over the (possibly dead) remote URL on every prepare,
        // including a smart-retry one.
        val localPath = track?.localFilePath
        return if (SmartRetryPolicy.localFileReady(localPath)) {
            MediaItem.Builder()
                .setUri(Uri.fromFile(java.io.File(localPath!!)))
                .setMediaMetadata(metadata)
                .build()
        } else {
            // Stream headers for this chapter were already applied to the
            // shared HTTP factory by prepareChapter (spec-13 T2) — the media
            // item itself carries only the URI and metadata.
            MediaItem.Builder()
                .setUri((resolvedStreamUrl ?: track?.url.orEmpty()).toUri())
                .setMediaMetadata(metadata)
                .build()
        }
    }

    /**
     * Starts [PlaybackService] so background playback survives the Activity
     * being destroyed. Called on every user-initiated play path.
     *
     * Uses `startService`, deliberately NOT `startForegroundService`: Media3's
     * MediaSessionService only calls `startForeground()` once playback is
     * actually playing (READY + playWhenReady). With a slow stream the 30s
     * startForeground deadline imposed on startForegroundService() would be
     * exceeded and the system would kill the app with
     * ForegroundServiceDidNotStartInTimeException (observed on device:
     * BUFFERING stream -> crash at 20:47:29). startService has no deadline,
     * and the service promotes itself to foreground the moment playback
     * starts. The call is always user-initiated while the app is in the
     * foreground, so the API 26+ background-start ban does not apply.
     */
    private fun ensurePlaybackServiceStarted() {
        try {
            context.startService(PlaybackService.playIntent(getPlayerContext()))
        } catch (e: Exception) {
            // e.g. IllegalStateException if a background start is ever rejected;
            // playback itself still works.
            Log.w("AudioPlayer", "Unable to start playback service", e)
        }
        // Media3 1.3.1 only promotes the service to foreground (and shows the
        // media notification) when at least one MediaController is connected to
        // the session: `MediaNotificationManager.shouldRunInForeground()`
        // returns false when `getConnectedControllerForSession() == null`.
        // Verified on device (OnePlus 8 Pro): with no controller the service
        // runs as a plain background service and the system kills it after
        // ~90s with "Stopping service due to app idle" even though playback
        // was PLAYING. Connect a controller we keep around for the process
        // lifetime; the UI still drives the same Player directly.
        ensureMediaControllerConnected()
    }

    /**
     * Connects a background [MediaController] to the session hosted by
     * [PlaybackService]. We never issue commands through it (the UI drives the
     * shared Player directly), but its mere presence tells Media3 the session
     * is controller-connected, which unlocks the foreground service + media
     * notification. It also exposes the session to Android Auto / headset
     * media buttons through the service's intent filter.
     */
    private var mediaControllerFuture: com.google.common.util.concurrent.ListenableFuture<MediaController>? = null
    private var mediaController: MediaController? = null

    private fun ensureMediaControllerConnected() {
        if (mediaController != null || mediaControllerFuture != null) return
        val token = SessionToken(
            getPlayerContext(),
            ComponentName(getPlayerContext(), PlaybackService::class.java)
        )
        val future = MediaController.Builder(getPlayerContext(), token).buildAsync()
        mediaControllerFuture = future
        future.addListener(
            {
                try {
                    mediaController = future.get()
                } catch (e: Exception) {
                    Log.w("AudioPlayer", "MediaController connect failed", e)
                }
            },
            ContextCompat.getMainExecutor(getPlayerContext())
        )
    }

    /**
     * @param cookieHeader #1722 — a session cookie already resolved on IO for
     *   this play; null keeps the cached value. Either way no Binder call
     *   happens here: this runs on the main thread.
     */
    fun play(cookieHeader: String? = null) {
        actualCastTerminal = null
        val wasPlaying = _playerState.value.isPlaying
        // The user's latest transport action owns the pending READY result.
        // In particular, play while BUFFERING must still start once ready.
        shouldAutoPlay = true
        // Spec-16 T2: the resume is recorded only when playback actually
        // starts again, and only after a break long enough to matter (or with
        // no break at all — a fresh start). Read the gap before the smart
        // rewind consumes the pause marker.
        val resumeGapMs = if (wasPlaying) null else pausedAtEpochMs?.let { now() - it }
        _playerState.value = _playerState.value.copy(
            isPlaying = true,
            // #1752: resuming is the listener acknowledging the hand-back.
            castSessionOutcome = null
        )
        ensurePlaybackServiceStarted()
        // Smart rewind (wayfinder #25): coming back from a pause rewinds a few
        // seconds to a few tens of seconds depending on how long the break was.
        applySmartRewindIfNeeded()
        if (!wasPlaying) {
            if (PlaybackEventFilter.shouldRecordResume(resumeGapMs, now())) {
                recordPlaybackEvent(PlaybackEventKind.RESUME)
            }
            playbackSegmentStartMs = now()
        }
        // ADR-0024 (#362): while casting, everything above ran unchanged (the
        // resume event, the segment start, the smart-rewind target written
        // into the state); only the engine command routes remotely.
        castEngineHook?.takeIf { it.isActive }?.let { hook ->
            hook.play()
            return
        }
        if (_playerState.value.isBuffering) return

        val mp = mediaPlayer
        if (mp != null) {
            try {
                // After an error/timeout the player sits in STATE_IDLE with a
                // stale error; re-prepare the current chapter instead of
                // issuing play() into a dead player.
                if (mp.playbackState == Player.STATE_READY || mp.playbackState == Player.STATE_ENDED) {
                    mp.play()
                } else if (currentChapter != null) {
                    prepareChapter(
                        _playerState.value.currentChapterIndex,
                        _playerState.value.currentPositionMs,
                        true,
                        cookieHeader = cookieHeader
                    )
                }
            } catch (e: Exception) {
                Log.e("AudioPlayer", "Error resume play", e)
                prepareChapter(
                    _playerState.value.currentChapterIndex,
                    _playerState.value.currentPositionMs,
                    true,
                    cookieHeader = cookieHeader
                )
            }
        } else {
            prepareChapter(
                _playerState.value.currentChapterIndex,
                _playerState.value.currentPositionMs,
                true,
                cookieHeader = cookieHeader
            )
        }
    }

    fun pause() {
        stopActualListening()
        // Cancel a prepare-time play request before touching the engine.
        // Otherwise a later READY callback resurrects playback after the user
        // has already pressed pause.
        shouldAutoPlay = false
        _playerState.value = _playerState.value.copy(isPlaying = false)
        // Record the pause moment (wayfinder #25): the resume rewind depends on
        // how long the listener has been away. Also persisted so a later app
        // restart can rewind too.
        // The optimistic seek target is not a new listening position. Keep the
        // last anchor on a quick second pause, including when seekTo failed.
        pendingRewind?.let { rewind ->
            val state = _playerState.value
            if (!isCasting && !rewind.checkpointConfirmed &&
                pendingManualProgressCheckpoint?.requestId != prepareRequestId &&
                rewind.bookId == state.currentBook?.id &&
                rewind.load == loadRequestSequence && rewind.prepare == prepareRequestId &&
                rewind.chapterId == state.chapters.getOrNull(state.currentChapterIndex)?.id) {
                _playerState.value = state.copy(currentPositionMs = rewind.fromMs)
                if (pendingResumeSeekMs == rewind.targetMs) pendingResumeSeekMs = rewind.fromMs
            }
        }
        pendingRewind = null
        pausedAtEpochMs = now()
        persistPausedAt(pausedAtEpochMs)
        // Spec-16 T2: record the pause only after a listening segment of at
        // least a minute — quick toggles are noise.
        if (PlaybackEventFilter.shouldRecordPause(playbackSegmentStartMs, now())) {
            recordPlaybackEvent(PlaybackEventKind.PAUSE)
        }
        playbackSegmentStartMs = null
        val hook = castEngineHook?.takeIf { it.isActive }
        if (hook != null) {
            // ADR-0024 (#362): the pause bookkeeping above (marker, event,
            // segment end) is shared; only the engine command is remote. A
            // receiver pause persists progress — there is no buffering gate
            // to honour remotely (the mirror state already carries truth).
            hook.pause()
        } else {
            mediaPlayer?.let { mp ->
                try {
                    // A buffering or focus-suppressed engine can still have
                    // playWhenReady armed even though isPlaying is false.
                    mp.pause()
                } catch (e: Exception) {
                    Log.e("AudioPlayer", "Error pause", e)
                }
            }
            if (_playerState.value.isBuffering) return
        }
        // ADR-0051 (spec-43 T6): a pause is an honest moment — push at once.
        saveCurrentProgressToDb(immediateSync = true)
    }

    fun togglePlayPause(cookieHeader: String? = null) {
        if (_playerState.value.isPlaying) {
            pause()
        } else {
            play(cookieHeader)
        }
    }

    fun seekTo(positionMs: Long, recordInHistory: Boolean = true) {
        actualCastTerminal = null
        actualListeningClock.flush()
        val prevPos = _playerState.value.currentPositionMs
        val chapterIdx = _playerState.value.currentChapterIndex
        val targetMs = positionMs.coerceIn(0L, _playerState.value.durationMs)

        if (recordInHistory) {
            // Position history (wayfinder #25): a big seek is remembered so the
            // UI can offer "Повернутися" back to where the listener was.
            seekHistory.recordSeek(prevPos, targetMs, chapterIdx)
            val jump = seekHistory.lastJump
            _playerState.value = _playerState.value.copy(
                currentPositionMs = targetMs,
                canUndoSeek = jump != null,
                undoFromPositionMs = jump?.fromPositionMs ?: 0L
            )
            // Spec-16 T2: a big seek is a discrete transition (from → to);
            // sub-threshold seeks and programmatic seeks (recordInHistory =
            // false) are noise and stay out of the log, matching SeekHistory.
            if (PlaybackEventFilter.shouldRecordSeek(prevPos, targetMs)) {
                recordPlaybackEvent(
                    kind = PlaybackEventKind.SEEK,
                    chapterIndex = chapterIdx,
                    positionSeconds = targetMs / 1000L,
                    fromPositionSeconds = prevPos / 1000L
                )
            }
        } else {
            _playerState.value = _playerState.value.copy(currentPositionMs = targetMs)
        }

        // A buffering receiver can seek now. Only its status can confirm the new checkpoint.
        castEngineHook?.takeIf { it.isActive }?.let { hook ->
            if (_playerState.value.isBuffering) {
                pendingManualProgressCheckpoint = ManualProgressCheckpoint(prepareRequestId, chapterIdx)
            } else {
                saveCurrentProgressToDb()
            }
            hook.seekTo(targetMs)
            return
        }

        // Seek requested while the engine is still preparing/buffering: the
        // player cannot honour it now, so arm the one-shot READY seek instead.
        // Zero also replaces any pending nonzero resume or rebuffer position.
        if (_playerState.value.isBuffering) {
            pendingResumeSeekMs = targetMs
            if (pendingRewind != null) {
                pendingManualProgressCheckpoint = ManualProgressCheckpoint(prepareRequestId, chapterIdx)
            }
            return
        }

        mediaPlayer?.let { mp ->
            try {
                mp.seekTo(targetMs)
                saveCurrentProgressToDb(confirmedLocal = true)
            } catch (e: Exception) {
                Log.e("AudioPlayer", "Error seeking", e)
            }
        }
    }

    fun skipForward(seconds: Int = 30) {
        skipBy(seconds * 1000L)
    }

    fun skipBackward(seconds: Int = 15) {
        skipBy(-seconds * 1000L)
    }

    private fun skipBy(deltaMs: Long) {
        val state = _playerState.value
        if (state.durationMs <= 0L) return
        var index = state.currentChapterIndex
        var positionMs = state.currentPositionMs + deltaMs
        fun durationMs(chapterIndex: Int): Long =
            if (chapterIndex == state.currentChapterIndex) state.durationMs
            else state.chapters.getOrNull(chapterIndex)?.durationSeconds?.times(1000L) ?: 0L
        fun available(chapterIndex: Int): Boolean {
            val track = playableChapters.getOrNull(chapterIndex)?.track ?: return false
            return SmartRetryPolicy.localAddressReady(track.localFilePath, track.url) ||
                !track.url.isNullOrBlank()
        }
        while (positionMs < 0L && index > 0) {
            val previousDurationMs = durationMs(index - 1)
            if (previousDurationMs <= 0L || !available(index - 1)) break
            index--
            positionMs += previousDurationMs
        }
        while (durationMs(index) > 0L && positionMs >= durationMs(index) &&
            index < state.chapters.lastIndex
        ) {
            if (durationMs(index + 1) <= 0L || !available(index + 1)) break
            positionMs -= durationMs(index)
            index++
        }
        positionMs = positionMs.coerceIn(0L, durationMs(index).coerceAtLeast(0L))
        if (index == state.currentChapterIndex) {
            seekTo(positionMs)
        } else {
            selectChapterWithHistory(index, autoPlay = state.isPlaying, startPositionMs = positionMs)
        }
    }

    fun nextChapter() {
        val chapters = _playerState.value.chapters
        val nextIdx = _playerState.value.currentChapterIndex + 1
        if (nextIdx in chapters.indices) {
            selectChapterWithHistory(nextIdx, autoPlay = _playerState.value.isPlaying)
        }
    }

    fun previousChapter() {
        val chapters = _playerState.value.chapters
        val prevIdx = _playerState.value.currentChapterIndex - 1
        if (prevIdx in chapters.indices) {
            selectChapterWithHistory(prevIdx, autoPlay = _playerState.value.isPlaying)
        } else {
            seekTo(0L)
        }
    }

    fun selectChapter(index: Int) {
        val state = _playerState.value
        if (index != state.currentChapterIndex && index in state.chapters.indices) {
            selectChapterWithHistory(index, autoPlay = true)
        }
    }

    private fun selectChapterWithHistory(index: Int, autoPlay: Boolean, startPositionMs: Long = 0L) {
        val state = _playerState.value
        seekHistory.recordChapterJump(state.currentPositionMs, state.currentChapterIndex, index)
        prepareChapter(index, startPositionMs = startPositionMs, autoPlay = autoPlay, checkpointOnReady = true)
        val jump = seekHistory.lastJump
        _playerState.value = _playerState.value.copy(
            canUndoSeek = jump != null,
            undoFromPositionMs = jump?.fromPositionMs ?: 0L
        )
    }

    fun setPlaybackSpeed(speed: Float) {
        actualListeningClock.flush()
        _playerState.value = _playerState.value.copy(playbackSpeed = speed)
        castEngineHook?.takeIf { it.isActive }?.let { it.setPlaybackSpeed(speed) } ?: applyPlaybackSpeed(speed)
        schedulePreferredSpeedSave(speed)
    }

    /**
     * Issue #752: the chosen speed is a property of the book, so it is
     * remembered automatically. Debounced so dragging the slider writes once,
     * not on every tick. The debounce is per book: a switch to another book
     * must not cancel an unsaved speed for the one that just left. No-op when
     * nothing is playing.
     */
    private fun schedulePreferredSpeedSave(speed: Float) {
        val book = _playerState.value.currentBook ?: return
        if (preferredSpeedSaveBookId == book.id) preferredSpeedSaveJob?.cancel()
        preferredSpeedSaveBookId = book.id
        preferredSpeedSaveJob = scope.launch(ioDispatcher) {
            delay(PREFERRED_SPEED_SAVE_DEBOUNCE_MS)
            listeningState.setPreferredSpeed(book.id, speed)
        }
    }

    /** Sets the global default speed applied to books without a saved one (wayfinder #26). */
    fun setDefaultSpeed(speed: Float) {
        playbackSettings.defaultSpeed = speed
    }

    /**
     * The "Повернутися" action (wayfinder #25): jumps back to the position the
     * listener was at before the last big seek.
     */
    fun undoLastSeek() {
        val jump = seekHistory.consumeUndo() ?: return
        _playerState.value = _playerState.value.copy(
            canUndoSeek = false,
            undoFromPositionMs = 0L
        )
        // Spec-16 T3: the jump back is itself a transition — logged as a SEEK
        // event so the log tells the truth. Its from-position is deliberately
        // withheld: with one-undo semantics an undo target must never become
        // the next candidate (that would re-offer the accident on restart).
        recordPlaybackEvent(
            kind = PlaybackEventKind.SEEK,
            chapterIndex = jump.chapterIndex,
            positionSeconds = jump.fromPositionMs / 1000L,
            fromPositionSeconds = null
        )
        if (jump.chapterIndex != _playerState.value.currentChapterIndex &&
            jump.chapterIndex in _playerState.value.chapters.indices
        ) {
            prepareChapter(jump.chapterIndex, jump.fromPositionMs, autoPlay = _playerState.value.isPlaying,
                checkpointOnReady = true)
        } else {
            // recordInHistory = false: the jump back is not a new candidate
            // (it was just logged explicitly above).
            seekTo(jump.fromPositionMs, recordInHistory = false)
        }
    }

    /**
     * Applies the smart rewind once when resuming from a pause (wayfinder #25,
     * ADR-0003). The rewind is written straight into the player state so it
     * also takes effect on a buffering resume (the READY listener seeks to the
     * state position); a ready engine is seeked directly. The target comes
     * from the ONE pure rule ([SmartRewind.rewoundPositionMs]) shared with the
     * across-restart resume path — no tiers or boundary behavior re-derived
     * here. Unchanged target (short pause / nothing to rewind) skips the seek.
     */
    private fun applySmartRewindIfNeeded() {
        val pausedAt = pausedAtEpochMs ?: return
        // Consume once in this process. Persisted consumption waits for the
        // matching seek witness and an actual local sample, atomically with position.
        pausedAtEpochMs = null
        val currentPos = _playerState.value.currentPositionMs
        val targetMs = SmartRewind.rewoundPositionMs(currentPos, now() - pausedAt)
        if (targetMs == currentPos || isCasting) {
            persistPausedAt(null)
            if (targetMs == currentPos) return
        } else {
            val state = _playerState.value
            val bookId = state.currentBook?.id ?: return
            pendingRewind = PendingRewind(
                bookId, loadRequestSequence, pausedAt, targetMs, currentPos,
                state.chapters.getOrNull(state.currentChapterIndex)?.id, prepareRequestId
            )
        }
        _playerState.value = _playerState.value.copy(currentPositionMs = targetMs)
        // ADR-0024 (#362): the rewind rule is player-agnostic (ADR-0003) — a
        // pause that happened on the receiver rewinds the receiver too.
        castEngineHook?.takeIf { it.isActive }?.let {
            it.seekTo(targetMs)
            return
        }
        mediaPlayer?.let { mp ->
            try {
                if (mp.playbackState == Player.STATE_READY) {
                    mp.seekTo(targetMs)
                } else {
                    // Engine not ready yet: arm the one-shot seek so the rewind
                    // position survives the pending READY (same consumed-once
                    // mechanism as [pendingResumeSeekMs]).
                    pendingResumeSeekMs = targetMs
                }
            } catch (_: Exception) {}
        }
    }

    private data class LocalProgressWrite(
        val periodicKey: Pair<String, String>?,
        var persist: suspend () -> Boolean,
        var afterSave: (() -> Unit)?
    )

    private val localProgressLock = Any()
    private val localProgressWrites = java.util.ArrayDeque<LocalProgressWrite>()
    private var localProgressWorker: Job? = null

    /** A quick return to the previous voice must read its last local write, without waiting for cloud sync. */
    internal suspend fun awaitPendingLocalProgress() {
        val saved = synchronized(localProgressLock) {
            if (localProgressWorker == null && localProgressWrites.isEmpty()) return
            val barrier = CompletableDeferred<Unit>()
            enqueueLocalProgress {
                barrier.complete(Unit)
                false
            }
            barrier
        }
        saved.await()
    }

    /** Enqueue before dispatch: the DAO mutex cannot recover an already reordered anchor read. */
    private fun enqueueLocalProgress(
        periodicKey: Pair<String, String>? = null,
        afterSave: (() -> Unit)? = null,
        persist: suspend () -> Boolean
    ) {
        synchronized(localProgressLock) {
            val tail = localProgressWrites.peekLast()
            if (periodicKey != null && tail != null && tail.periodicKey == periodicKey) {
                // Only an adjacent, not-yet-started periodic sample may be replaced.
                tail.persist = persist
                tail.afterSave = afterSave
            } else {
                localProgressWrites.addLast(LocalProgressWrite(periodicKey, persist, afterSave))
            }
            startLocalProgressWorker()
        }
    }

    /** Called under localProgressLock; no network operation runs in this worker. */
    private fun startLocalProgressWorker() {
        if (localProgressWorker != null || localProgressWrites.isEmpty()) return
        val worker = scope.launch(ioDispatcher, start = kotlinx.coroutines.CoroutineStart.LAZY) {
            try {
                while (true) {
                    val write = synchronized(localProgressLock) { localProgressWrites.pollFirst() } ?: break
                    try {
                        if (write.persist()) write.afterSave?.invoke()
                    } catch (cancelled: kotlinx.coroutines.CancellationException) {
                        throw cancelled
                    } catch (failure: Exception) {
                        Log.w("AudioPlayer", "progress save failed=${failure.javaClass.simpleName}")
                    }
                }
            } finally {
                synchronized(localProgressLock) {
                    localProgressWorker = null
                    startLocalProgressWorker()
                }
            }
        }
        localProgressWorker = worker
        worker.start()
    }

    private fun persistPausedAt(epochMs: Long?) {
        val book = _playerState.value.currentBook ?: return
        val bookId = book.id
        enqueueLocalProgress {
            listeningState.updatePausedAt(bookId, epochMs)
            true
        }
    }

    private fun applyPlaybackSpeed(speed: Float) {
        mediaPlayer?.let { mp ->
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    mp.setPlaybackParameters(PlaybackParameters(speed))
                }
            } catch (e: Exception) {
                Log.e("AudioPlayer", "Speed change error", e)
            }
        }
    }

    /**
     * Arms the sleep timer (spec-22 T5).
     *
     * - `0` — cancels any active timer and restores volume.
     * - `-1` — «до кінця розділу»: stops exactly at the current chapter's
     *   boundary (recomputed on manual chapter switches).
     * - positive — minutes until stop.
     *
     * All countdown/fade/shake/finish behaviour lives in [SleepTimerModule].
     */
    fun setSleepTimer(minutes: Int) {
        when {
            minutes == 0 -> sleepTimerModule.clear()
            minutes == -1 -> {
                val state = _playerState.value
                val remainingMs = (state.durationMs - state.currentPositionMs)
                    .coerceAtLeast(1_000L)
                sleepTimerModule.startEndOfChapter(remainingMs)
            }
            else -> sleepTimerModule.start(minutes)
        }
    }

    /**
     * Canonical +15-minute command for both the visible timer action and the
     * optional shake shortcut. The exact current remainder is preserved; an
     * end-of-chapter timer becomes an ordinary timed remainder.
     *
     * @return the new exact remainder in seconds, or `0` when no timer is active.
     */
    fun extendSleepTimerBy15Minutes(): Int = sleepTimerModule.extendBy15Minutes()

    /** Testable boundary used as the shake callback. */
    internal fun handleSleepTimerShake(): Int = sleepTimerModule.extendBy15Minutes()

    private fun createSleepTimerModule(): SleepTimerModule = SleepTimerModule(
        ticker = CountDownSleepTicker(),
        shakeSource = ShakeDetectorSource(context),
        effects = sleepTimerEffects
    )

    /**
     * The manager's ports for every timer-caused effect (#1573): the module
     * decides WHAT happens; this adapter decides how it touches the player.
     */
    private val sleepTimerEffects: SleepTimerEffects = object : SleepTimerEffects {
        override fun onState(snapshot: SleepTimerSnapshot) {
            _playerState.value = _playerState.value.copy(
                sleepTimerMinutes = snapshot.minutes,
                sleepTimerRemainingSeconds = snapshot.remainingSeconds,
                isSleepTimerEndOfChapter = snapshot.isEndOfChapter
            )
        }

        override fun setFadeVolume(volume: Float) {
            // The fade tick was cast-aware before #1573 and stays cast-aware.
            val hook = castEngineHook?.takeIf { it.isActive }
            if (hook != null) {
                try { hook.setVolume(volume) } catch (_: Exception) {}
            } else {
                try { mediaPlayer?.volume = volume } catch (_: Exception) {}
            }
        }

        override fun restoreVolume() {
            // Cancel/extend reset only the LOCAL engine, exactly as the old
            // `try { mediaPlayer?.volume = 1.0f }` did; a cast session is not
            // re-volumed by those paths.
            try { mediaPlayer?.volume = 1.0f } catch (_: Exception) {}
        }

        override fun restoreVolumeAfterFinish() {
            val hook = castEngineHook?.takeIf { it.isActive }
            if (hook != null) {
                try { hook.setVolume(1.0f) } catch (_: Exception) {}
            } else {
                try { mediaPlayer?.volume = 1.0f } catch (_: Exception) {}
            }
        }

        override fun pause() = this@AudioPlayerManager.pause()

        override fun writeAutoBookmark(context: SleepTimerStopContext) {
            val bookId = context.bookId ?: return
            scope.launch(ioDispatcher) {
                listeningState.addBookmark(
                    BookmarkEntity(
                        bookId = bookId,
                        chapterIndex = context.chapterIndex,
                        chapterTitle = context.chapterTitle,
                        timestampSeconds = context.positionSeconds,
                        note = "Авто-закладка (Таймер сну)"
                    ),
                    chapterId = context.chapterId
                )
            }
        }

        override fun recordTimerStop(context: SleepTimerStopContext) {
            recordPlaybackEvent(
                kind = PlaybackEventKind.TIMER_STOP,
                chapterIndex = context.chapterIndex,
                positionSeconds = context.positionSeconds
            )
        }

        override fun emitNotice(notice: SleepTimerNotice) {
            _sleepTimerNotices.tryEmit(notice)
        }

        override fun onEndOfChapterArmed() {
            this@AudioPlayerManager.onEndOfChapterArmed.invoke()
        }

        override fun stopContext(): SleepTimerStopContext {
            val state = _playerState.value
            val chapterIndex = state.currentChapterIndex
            val chapter = state.chapters.getOrNull(chapterIndex)
            return SleepTimerStopContext(
                bookId = state.currentBook?.id,
                chapterIndex = chapterIndex,
                chapterTitle = chapter?.title ?: "Глава ${chapterIndex + 1}",
                positionSeconds = state.currentPositionMs / 1_000L,
                chapterId = chapter?.id
            )
        }
    }

    internal fun onCastAutoTransition() {
        if (isCasting) sleepTimerModule.onChapterCompleted()
    }

    private fun onChapterCompleted(confirmedPositionMs: Long? = null) {
        stopActualListening()
        val nextIdx = _playerState.value.currentChapterIndex + 1
        val chapters = _playerState.value.chapters
        val state = _playerState.value
        val finalPosition = confirmedPositionMs?.coerceAtLeast(0L)
            ?: state.durationMs.takeIf { it > 0L } ?: state.currentPositionMs
        if (state.isSleepTimerEndOfChapter) {
            _playerState.value = state.copy(currentPositionMs = finalPosition)
            sleepTimerModule.onChapterCompleted()
            if (nextIdx in chapters.indices) return
        }
        if (nextIdx in chapters.indices) {
            prepareChapter(nextIdx, startPositionMs = 0L, autoPlay = true)
        } else {
            _playerState.value = _playerState.value.copy(isPlaying = false, currentPositionMs = finalPosition)
            // Spec-16 T2: reaching the end of the book is a completion — one
            // discrete event per listening cycle (the listener and the progress
            // tracker can both observe the end; completionLogged dedupes).
            if (!completionLogged) {
                completionLogged = true
                _playerState.value.currentBook?.id?.let(onBookCompleted)
                recordPlaybackEvent(
                    kind = PlaybackEventKind.COMPLETED,
                    chapterIndex = _playerState.value.chapters.lastIndex.coerceAtLeast(0),
                    positionSeconds = finalPosition / 1000L
                 )
             }
            // A short final chapter may end before the first sampled checkpoint.
            saveCurrentProgressToDb(immediateSync = true, confirmedLocal = !isCasting)
        }
    }

    private fun startProgressTracker() {
        updateProgressJob?.cancel()
        updateProgressJob = scope.launch {
            var ticksSinceSave = 0
            var lastSavedSecond: Long? = null
            var lastSavedChapter: String? = null
            while (isActive) {
                delay(1000L)
                val state = _playerState.value
                val remote = castEngineHook?.isActive == true
                val actuallyPlaying = if (remote) actualCastPlaying else
                    state.isPlaying && !state.isBuffering && mediaPlayer?.isPlaying == true
                // #1173: the heartbeat corrects drift, it does not invent
                // evidence — a running interval keeps the evidence it started
                // with (and an interval it has to open reports time with none).
                updateActualListening(actuallyPlaying, state.currentBook?.id, listeningOffline, listeningCast)
                actualListeningClock.flush()
                if (state.isPlaying && !state.isBuffering) {
                    var newPos = state.currentPositionMs
                    var observedLocalMotion = false
                    // #1750: while the receiver owns playback, the local engine
                    // is stopped and its position is stale. Only the mirror may
                    // feed the tracker (and therefore the database).
                    if (!remote) {
                        val mp = mediaPlayer

                        if (mp != null) {
                            try {
                                if (mp.isPlaying) {
                                    newPos = mp.currentPosition
                                    observedLocalMotion = pendingRewind?.let {
                                        val sameSession = it.prepare == prepareRequestId && it.load == loadRequestSequence &&
                                            it.bookId == state.currentBook?.id &&
                                            it.chapterId == state.chapters.getOrNull(state.currentChapterIndex)?.id
                                        val previousActive = it.lastActiveSampleMs
                                        val insideRewind = newPos > it.targetMs && newPos < it.fromMs
                                        val resumedBeyondOld = previousActive != null && previousActive >= it.fromMs &&
                                            newPos > previousActive
                                        if (sameSession) it.lastActiveSampleMs = newPos
                                        sameSession && newPos != it.fromMs &&
                                            ((it.seekLanded && newPos > it.targetMs) || insideRewind || resumedBeyondOld)
                                    } ?: true
                                }
                            } catch (e: Exception) {
                                // Ignore get position errors
                            }
                        }
                    }

                    // Cast ends only on an owned raw receiver FINISHED; UI/site duration is not evidence.
                    if (!remote && !state.isSleepTimerEndOfChapter && state.durationMs > 0L && newPos >= state.durationMs) {
                        onChapterCompleted()
                    } else {
                        _playerState.value = state.copy(currentPositionMs = newPos)
                        sleepTimerModule.onChapterProgress(state.durationMs, newPos)
                        // A fast player can skip every fifth second between samples.
                        // Leave room for the next tick and the DB's whole-second precision.
                        // An unconfirmed rewind sample is not a scheduled persistence checkpoint.
                        if (!remote && pendingRewind != null && !observedLocalMotion) continue
                        val second = newPos / 1000L
                        val chapterId = state.chapters.getOrNull(state.currentChapterIndex)?.id
                        val previous = lastSavedSecond.takeIf { chapterId == lastSavedChapter }
                        ticksSinceSave++
                        if (previous == null || second < previous || ticksSinceSave >= 5 ||
                            newPos - previous * 1000L + state.playbackSpeed * 1000 >= 5000
                        ) {
                            if (previous != second) saveCurrentProgressToDb(periodic = true, confirmedLocal = observedLocalMotion)
                            lastSavedChapter = chapterId
                            lastSavedSecond = second
                            ticksSinceSave = 0
                        }
                    }
                }
            }
        }
    }

    /**
     * Writes the player-reported duration back into the chapter row when the
     * engine actually knows it. The book's total duration is only recomputed
     * once EVERY chapter has a real duration — until then the site's own
     * "Триває:" value (stored via updateBookStats) stays authoritative, so a
     * partially-played book never shows a shrunken partial sum.
     */
    private fun persistRealDurationIfKnown(durationMs: Long) {
        val book = _playerState.value.currentBook ?: return
        val chapter = currentChapter ?: return
        if (durationMs <= 0L) return
        val seconds = durationMs / 1000L
        // #528 — a stream that reports a drastically SHORTER duration must not
        // poison the chapter. A 52-second interstitial read as a 28-minute
        // chapter overwrote 16 chapters with 52 s, and the player then stopped
        // at that mark for every listener. The real duration never collapses
        // like that, so a collapse is evidence the stream was not the book:
        // keep the known-good value instead.
        val known = chapter.durationSeconds
        if (!ChapterDurationPolicy.shouldAccept(known, seconds)) {
            Log.w(
                "AudioPlayer",
                "refusing to shrink chapter duration: known=${known}s measured=${seconds}s"
            )
            return
        }
        scope.launch(ioDispatcher) {
            listeningState.updateChapterDuration(chapter.id, seconds)
            val chapters = chapterFetcher(book.id)
            if (chapters.isNotEmpty() && chapters.all { it.chapter.durationSeconds > 0L }) {
                listeningState.updateBookStats(
                    book.id,
                    chapters.size,
                    chapters.sumOf { it.chapter.durationSeconds }
                )
            }
        }
    }

    private fun checkpointBeforeBookSwitch(nextBookId: String) {
        val state = _playerState.value
        val outgoing = state.currentBook ?: return
        if (outgoing.id == nextBookId || state.isBuffering) return
        if (isCasting) {
            val position = actualCastPosition?.takeIf {
                actualCastPlaying && it.bookId == outgoing.id && it.loadRequest == loadRequestSequence
            } ?: return
            // A repeated receiver status can lag behind an already queued mirror.
            // Explicit seeks update the checkpoint via the normal seek path.
            val saved = lastCastCheckpoint
            val advances = saved == null || position.chapterIndex > saved.chapterIndex ||
                (position.chapterIndex == saved.chapterIndex && position.positionMs > saved.positionMs)
            if (advances && position != castSampleAtLastSave && actualCastTerminal == null) {
                saveCurrentProgressToDb(confirmedCastPosition = position)
            }
        } else {
            val chapter = state.chapters.getOrNull(state.currentChapterIndex) ?: return
            if (!state.isPlaying || currentChapter?.id != chapter.id || chapter.bookId != outgoing.id) return
            // A pending rewind is only a seek target until we observe playback.
            if (pendingRewind?.let { it.bookId == outgoing.id && it.load == loadRequestSequence } == true) return
            val position = runCatching { mediaPlayer?.takeIf { it.isPlaying }?.currentPosition }
                .getOrNull()?.takeIf { it >= 0L } ?: return
            saveCurrentProgressToDb(localPositionMs = position)
        }
        persistPausedAt(now())
    }

    private fun saveCurrentProgressToDb(immediateSync: Boolean = false, expectedPrepareRequestId: Long? = null,
        confirmedCastPosition: CastPositionEvidence? = null, periodic: Boolean = false, confirmedLocal: Boolean = false,
        localPositionMs: Long? = null) {
        val book = _playerState.value.currentBook ?: return
        val currentChapter = confirmedCastPosition?.chapterIndex ?: _playerState.value.currentChapterIndex
        val chapterId = _playerState.value.chapters.getOrNull(currentChapter)?.id ?: return
        val posSec = (confirmedCastPosition?.positionMs ?: localPositionMs ?: _playerState.value.currentPositionMs) / 1000L
        val rewind = pendingRewind?.takeIf { it.bookId == book.id && it.load == loadRequestSequence }
        if (rewind != null && !confirmedLocal && confirmedCastPosition == null) return
        // The queued write can still be waiting for IO when pause arrives.
        if (isCasting) {
            castSampleAtLastSave = actualCastPosition
            lastCastCheckpoint = CastPositionEvidence(book.id, currentChapter, loadRequestSequence,
                confirmedCastPosition?.positionMs ?: _playerState.value.currentPositionMs)
        }
        rewind?.checkpointConfirmed = true
        enqueueLocalProgress(
            periodicKey = if (periodic) book.id to chapterId else null,
            afterSave = {
                // Cloud latency never holds the next local checkpoint hostage.
                scope.launch(ioDispatcher) { progressSync?.pushAfterSave(book.id, immediate = immediateSync) }
            }
        ) {
            if (expectedPrepareRequestId != null && expectedPrepareRequestId != prepareRequestId) {
                false
            } else {
                // Captured book/chapter identity survives a later book switch.
                listeningState.updateProgressForChapter(book.id, chapterId, posSec, consumedPauseAt = rewind?.pausedAt)
                if (rewind != null) withContext(Dispatchers.Main.immediate) {
                    if (pendingRewind === rewind) pendingRewind = null
                }
                true
            }
        }
    }

    /**
     * Appends a discrete transition to the event log through the repository
     * seam (spec-16 T2). The player never touches the DAO for events — every
     * capture funnels through [com.slukhayka.audiobooks.data.listening.ListeningStateStore.recordPlaybackEvent], which
     * writes the row and compacts the (book, source) bucket. The timestamp is
     * the manager's injectable clock so tests stay free of the wall clock.
     */
    private fun recordPlaybackEvent(
        kind: String,
        chapterIndex: Int = _playerState.value.currentChapterIndex,
        positionSeconds: Long = _playerState.value.currentPositionMs / 1000L,
        fromPositionSeconds: Long? = null
    ) {
        val book = _playerState.value.currentBook ?: return
        val bookId = book.id
        val chapterId = _playerState.value.chapters.getOrNull(chapterIndex)?.id
        scope.launch(ioDispatcher) {
            // ADR-0007: the event log is history — rows are written with
            // sourceKey = "" (the store's default).
            listeningState.recordPlaybackEvent(
                bookId = bookId,
                kind = kind,
                chapterIndex = chapterIndex,
                positionSeconds = positionSeconds,
                fromPositionSeconds = fromPositionSeconds,
                timestampMs = now(),
                chapterId = chapterId
            )
        }
    }

    fun release() {
        audioEffectsEditionId = null
        releaseAudioEffects()
        resetActualCastReceiverEvidence()
        sleepTimerModule.release()
        updateProgressJob?.cancel()
        // Code-review HIGH #1 (post-Wave-1 review): without this, a prepare
        // timeout coroutine launched by `prepareChapter` can outlive the
        // manager and mutate `_playerState.value` after the test (or a
        // future onStop hook) releases the underlying player.
        prepareTimeoutJob?.cancel()
        pendingResumeSeekMs = -1L
        mediaController?.release()
        mediaController = null
        mediaControllerFuture?.let { MediaController.releaseFuture(it) }
        mediaControllerFuture = null
        mediaPlayer?.release()
        mediaPlayer = null
        // #1173 (T9): the manager is being torn down — the listener stopped,
        // they did not pause. Reported after the teardown above, and after the
        // interval `resetActualCastReceiverEvidence` already flushed, so the
        // open session can never outlive a half-released engine.
        reportListeningStopped()
    }

    /**
     * Stops playback and resets the manager to a pristine, empty state.
     *
     * Spec #8 ticket T3: deleting a book that is currently playing must stop
     * the player and clear the whole [PlayerState] (book, chapters, position)
     * so no "ghost" session survives. Unlike [release] the underlying player
     * instance is kept alive — the app-scoped manager stays usable for the
     * next book the user picks.
     */
    fun stopAndClear() {
        audioEffectsEditionId = null
        releaseAudioEffects()
        pendingRewind = null
        resetActualCastReceiverEvidence()
        structureReloadSequence++
        loadRequestSequence++
        prepareRequestId++
        castEngineHook?.takeIf { it.isActive }?.stopAndClear()
        // The session is gone: forget the timer state too, not just the ticker.
        sleepTimerModule.reset()
        prepareTimeoutJob?.cancel()
        // Deliberately NOT persisting progress here: the caller (deleteBook)
        // removes the book's progress row right after, so a save would race it
        // and could re-insert an orphaned row for a deleted bookId (code-review
        // MEDIUM). The book is gone — its position goes with it.
        mediaPlayer?.let { mp ->
            try {
                mp.pause()
                mp.stop()
            } catch (e: Exception) {
                Log.e("AudioPlayer", "Error stopping player", e)
            }
        }
        currentChapter = null
        currentTrack = null
        playableChapters = emptyList()
        shouldAutoPlay = false
        pendingResumeSeekMs = -1L
        // Spec-16 T2: a cleared session has no segment, no source history and
        // no pending completion — the next load starts a fresh trail.
        playbackSegmentStartMs = null
        lastPreparedChapterIndex = null
        completionLogged = false
        lastLoadedBookId = null
        _playerState.value = PlayerState()
        // #1173 (T9): the engine is stopped, not paused — the open session
        // ends at the interval flushed at the top of this method.
        reportListeningStopped()
    }

    companion object {
        /** Prepare timeout for a chapter stream: 45 seconds. */
        const val PREPARE_TIMEOUT_MS: Long = 45_000L

        /** Speed presets (wayfinder #26): 0.5x–3.0x with a 0.25 step. */
        val SPEED_PRESETS: List<Float> = listOf(0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 2.0f, 2.5f, 3.0f)

        const val SPEED_MIN: Float = 0.5f
        const val SPEED_MAX: Float = 3.0f

        /** Issue #752: how long a speed change settles before it is saved. */
        const val PREFERRED_SPEED_SAVE_DEBOUNCE_MS: Long = 500L

        /** Issue #752: MediaSession notification seek steps, matching the UI. */
        const val SEEK_BACK_INCREMENT_MS: Long = 15_000L
        const val SEEK_FORWARD_INCREMENT_MS: Long = 30_000L
    }

}

/**
 * #1413 — may the ENGINE correct the transport button's state?
 *
 * `play()` sets `isPlaying = true` optimistically, before the engine starts,
 * so the button responds instantly. Nothing used to correct that optimism when
 * the stream never started — the usual case being an expired signed YouTube
 * URL after a pause. The button then read "playing" over silence, and the
 * listener had to tap twice: the first tap silently turned into a pause.
 *
 * The decision is extracted here because the listener that uses it is
 * entangled with Media3, so this rule can be pinned by a JVM test. It is
 * narrow on purpose:
 *
 *  * only a genuinely settled, NOT-playing engine may correct the state;
 *  * buffering is a transition (seek, next chapter, re-prepare), not a stop —
 *    flipping the button on every seek would be a worse defect than the one
 *    being fixed;
 *  * a transport that already reads "paused" has nothing to correct.
 */
internal object TransportStateReconciliation {
    fun shouldClearPlayback(
        engineIsPlaying: Boolean,
        transportIsPlaying: Boolean,
        transportIsBuffering: Boolean,
        enginePlaybackState: Int
    ): Boolean =
        !engineIsPlaying &&
            transportIsPlaying &&
            !transportIsBuffering &&
            enginePlaybackState != Player.STATE_BUFFERING
}
