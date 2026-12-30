package com.slukhayka.audiobooks.player

import android.annotation.SuppressLint
import android.content.Context
import android.net.wifi.WifiManager
import android.os.PowerManager
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.media3.cast.CastPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import com.google.android.gms.cast.MediaStatus
import com.google.android.gms.cast.framework.media.RemoteMediaClient
import com.google.android.gms.cast.framework.CastContext
import com.slukhayka.audiobooks.App
import com.google.android.gms.cast.framework.CastSession
import com.google.android.gms.cast.framework.SessionManagerListener
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailabilityLight
import com.slukhayka.audiobooks.data.source.HttpFetcher
import com.slukhayka.audiobooks.data.source.ResolvedAudioStream
import java.util.concurrent.Executor

/**
 * ADR-0024 (#362): owns the cast session end to end. The receiver NEVER
 * touches the internet — it plays tokenized URLs of the [PlaybackProxy]
 * raised on this phone, and the proxy alone fetches upstream bytes through
 * the shared transport (per-source Referer, privacy route, DoH). While a
 * session is live this controller is the [CastEngineHook] inside
 * [AudioPlayerManager] (one branch point per command, engine boundary only)
 * and its [CastPlayer] becomes the MediaSession player, so the notification,
 * hardware media buttons and the UI keep working unchanged. Wake + Wi-Fi
 * locks keep the proxy alive with the screen off.
 *
 * Honest states (#362 AC): a book whose current chapter has no stream Source
 * cannot cast — the takeover aborts with an explanation, never a mystery;
 * a successful takeover stops the phone engine (#1750); a lost receiver ends
 * the session, the local engine re-prepares PAUSED at the mirrored position,
 * and the hand-back is a distinct ended/lost/error notice (#1752, #1751),
 * never a silent pause or a silent still-"active" cast.
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class CastPlaybackController(
    private val context: Context,
    private val managerProvider: () -> AudioPlayerManager,
    private val streamUrlHealer: (suspend (String, Int, String) -> String?)? = null,
    private val streamUrlResolver: (suspend (String) -> ResolvedAudioStream?)? = null,
    private val mainExecutor: Executor = ContextCompat.getMainExecutor(context),
    private val onActiveChanged: (Boolean) -> Unit = {}
) : CastEngineHook, SessionManagerListener<CastSession> {

    private val manager: AudioPlayerManager get() = managerProvider()
    private val fetcher: HttpFetcher = HttpFetcher()

    @Volatile
    private var castPlayer: CastPlayer? = null

    private var proxy: PlaybackProxy? = null
    private var upstream: CastUpstream? = null
    private var receiverClient: RemoteMediaClient? = null
    private var receiverCallback: RemoteMediaClient.Callback? = null
    private var receiverChapters: Map<String, Int> = emptyMap()
    private var lastFinishedReceiverItem: Pair<Int, String>? = null
    private var receiverErrorHandled = false

    private var bookId: String? = null

    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null

    internal var sessionPlayerSwapper: ((Player?) -> Unit)? = null

    override val isActive: Boolean
        get() = castPlayer != null

    fun bind() {
        val castContext = castContextOrNull() ?: return
        castContext.sessionManager.addSessionManagerListener(this, CastSession::class.java)
    }

    fun isCastAvailable(): Boolean = castContextOrNull() != null

    private fun castContextOrNull(): CastContext? = try {
        if (
            GoogleApiAvailabilityLight.getInstance()
                .isGooglePlayServicesAvailable(context) == ConnectionResult.SUCCESS
        ) {
            CastContext.getSharedInstance(context)
        } else {
            null
        }
    } catch (e: Exception) {
        Log.w(TAG, "Cast unavailable", e)
        null
    }

    override fun onSessionStarted(session: CastSession, sessionId: String) {
        beginCasting(session)
    }

    override fun onSessionResumed(session: CastSession, wasSuspended: Boolean) {
        if (isActive) observeReceiver(session.remoteMediaClient, preserveTerminalPosition = true) else beginCasting(session)
    }

    override fun onSessionStarting(session: CastSession) = Unit
    override fun onSessionStartFailed(session: CastSession, error: Int) = Unit
    override fun onSessionEnding(session: CastSession) = clearReceiverObservation(preserveTerminalPosition = true)
    override fun onSessionSuspended(session: CastSession, reason: Int) = clearReceiverObservation(preserveTerminalPosition = true)
    override fun onSessionResuming(session: CastSession, sessionId: String) = Unit
    override fun onSessionResumeFailed(session: CastSession, error: Int) = clearReceiverObservation(preserveTerminalPosition = true)
    override fun onSessionEnded(session: CastSession, error: Int) {
        // #1752 — CastStatusCodes.SUCCESS (0) is a deliberate end; anything
        // else is a dropped receiver connection. They must not read the same
        // to the listener.
        endCasting(castSessionOutcomeFor(error))
    }

    private fun beginCasting(session: CastSession) {
        if (isActive) return
        val state = manager.castSnapshot()
        val book = state.currentBook
        val playable = manager.playableTracksForCast()
        val startIndex = state.currentChapterIndex
        if (book == null || startIndex !in state.chapters.indices ||
            playable.size != state.chapters.size ||
            playable.indices.any { playable[it].chapter.id != state.chapters[it].id }
        ) {
            abortTakeover(session, NO_STREAM_EXPLANATION)
            return
        }
        // ADR-0043 §5 / #1185 T6 — a local book (or a mixed one with local
        // chapters) has no address the receiver could fetch: refuse honestly,
        // before a proxy is raised or a session pretends to start.
        val chapterAddresses = playable.map { it.track?.url }
        CastAvailability.refusal(chapterAddresses)?.let { refusal ->
            abortTakeover(session, refusal)
            return
        }
        val wifiAddress = PlaybackProxy(PlaybackProxy.Upstream { _, _ -> null }).wifiBindAddress()
        if (wifiAddress == null) {
            abortTakeover(session, NO_WIFI_EXPLANATION)
            return
        }

        bookId = book.id
        val chapterUrls = chapterAddresses.requireNoNulls()

        // #1751 — the proxy's upstream resolves YouTube watch URLs through the
        // same per-use resolver the local engine uses, and the resolved stream
        // carries its real MIME family so the proxy can prove the playlist's
        // declaration; fetching the identity itself would only hand the
        // receiver HTML.
        val upstream = CastUpstream(
            chapterUrls = chapterUrls,
            bookId = bookId,
            fetcher = fetcher,
            resolver = streamUrlResolver,
            healer = streamUrlHealer
        )
        this.upstream = upstream

        val proxy = PlaybackProxy(upstream = upstream::open, bindAddress = wifiAddress)
        val started = proxy.start()
        if (started == null) {
            abortTakeover(session, PROXY_START_FAILED)
            return
        }
        this.proxy = proxy
        acquireLocks()

        val host = wifiAddress.hostAddress
        if (host == null) {
            abortTakeover(session, NO_WIFI_EXPLANATION)
            return
        }
        val items = state.chapters.mapIndexed { index, chapter ->
            val url = chapterUrls[index]
            MediaItem.Builder()
                .setUri(castUri(started, host, index))
                .setMediaId(index.toString())
                .setMimeType(castMimeType(url))
                .setMediaMetadata(
                    MediaMetadata.Builder()
                        .setMediaType(MediaMetadata.MEDIA_TYPE_AUDIO_BOOK_CHAPTER)
                        .setTitle(chapter.title)
                        .setArtist(book.mediaSessionArtist())
                        .setAlbumTitle(book.title)
                        .apply { book.coverImageUrl?.let { setArtworkUri(android.net.Uri.parse(it)) } }
                        .build()
                )
                .build()
        }
        val castContext = castContextOrNull()
        if (castContext == null) {
            endCasting()
            return
        }
        // #1750 — the snapshot above captured the local position. Only now,
        // once the takeover is committed, stop the phone engine. Public pause()
        // is deliberately NOT used: it would record a PAUSE event and a
        // smart-rewind marker for a stop the listener did not ask for.
        val player = CastPlayer(castContext)
        player.addListener(object : Player.Listener {
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                if (player === castPlayer && reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO) {
                    manager.onCastAutoTransition()
                }
            }

            override fun onEvents(player: Player, events: Player.Events) {
                mirrorFrom(player)
            }
        })
        castPlayer = player
        manager.activateCastTakeover()
        receiverChapters = items.associate { it.localConfiguration!!.uri.toString() to it.mediaId.toInt() }
        lastFinishedReceiverItem = null
        receiverErrorHandled = false
        observeReceiver(session.remoteMediaClient)
        player.setMediaItems(items, startIndex, state.currentPositionMs)
        player.prepare()
        if (state.isPlaying) player.play()
        player.setPlaybackSpeed(state.playbackSpeed)
        onActiveChanged(true)

        sessionPlayerSwapper?.invoke(player)

        Log.i(TAG, "Casting «${book.title}» ch$startIndex @${state.currentPositionMs}ms")
    }

    private fun abortTakeover(session: CastSession, explanation: String) {
        manager.mirrorCastState { it.copy(lastErrorMsg = explanation) }
        stopTransport()
        runCatching { castContextOrNull()?.sessionManager?.endCurrentSession(true) }
    }

    /**
     * Ends the active cast session and hands playback back to the phone.
     *
     * [outcome] is null when a takeover never became active (no listener-facing
     * message); otherwise it records whether the listener disconnected
     * deliberately, the receiver was lost, or it could not play the bytes
     * (#1751). The hand-back method writes it AFTER its `prepareChapter`,
     * because that prepare clears `lastErrorMsg`.
     */
    private fun endCasting(outcome: CastSessionOutcome? = null, handBack: Boolean = true) {
        val resume = castPlayer?.takeIf { handBack }?.let { player ->
            manager.captureCastResumePosition(
                runCatching { player.currentMediaItemIndex }.getOrDefault(0),
                runCatching { player.currentPosition }.getOrDefault(0L).coerceAtLeast(0L))
        }
        clearReceiverObservation()
        receiverChapters = emptyMap()
        lastFinishedReceiverItem = null
        receiverErrorHandled = false
        val player = castPlayer
        if (player == null) {
            // A takeover may have failed after the proxy was raised; nothing
            // may keep the listener, locks or session alive in that case.
            stopTransport()
            return
        }
        castPlayer = null
        onActiveChanged(false)

        if (!handBack) {
            runCatching { player.stop() }
            runCatching { player.clearMediaItems() }
            bookId = null
        }
        val speed = runCatching { player.playbackParameters.speed }.getOrDefault(
            manager.castSnapshot().playbackSpeed
        )
        runCatching { player.release() }

        stopTransport()

        sessionPlayerSwapper?.invoke(null)

        val (chapterIndex, positionMs) = resume ?: return
        manager.finishCastHandback(outcome, chapterIndex, positionMs, speed)
        Log.i(TAG, "Cast ended (${outcome ?: "aborted"}) → local paused at ch$chapterIndex @$positionMs")
    }

    private fun stopTransport() {
        proxy?.stop()
        proxy = null
        upstream = null
        releaseLocks()
    }

    /** CastPlayer masks play requests optimistically. Only a received receiver status is evidence. */
    private fun observeReceiver(client: RemoteMediaClient?, preserveTerminalPosition: Boolean = false) {
        clearReceiverObservation(resumingActiveSession = preserveTerminalPosition)
        if (client == null) return
        receiverClient = client
        receiverErrorHandled = false
        val callback = object : RemoteMediaClient.Callback() {
            override fun onStatusUpdated() {
                if (receiverClient !== client || castPlayer == null) return
                val status = client.mediaStatus
                val contentUrl = status?.mediaInfo?.contentUrl
                val chapterIndex = receiverChapters[contentUrl]
                val owner = bookId
                val ownMedia = chapterIndex != null && owner != null &&
                    manager.castSnapshot().currentBook?.id == owner
                val actuallyPlaying = ownMedia && status?.playerState == MediaStatus.PLAYER_STATE_PLAYING &&
                    !client.isPlayingAd
                if (actuallyPlaying) lastFinishedReceiverItem = null
                // IDLE commonly resets streamPosition to zero before our callback.
                // Keep the last raw position of this owned chapter, never a UI/command estimate.
                val hasPosition = ownMedia && status != null &&
                    status.playerState in setOf(MediaStatus.PLAYER_STATE_PLAYING,
                        MediaStatus.PLAYER_STATE_PAUSED, MediaStatus.PLAYER_STATE_BUFFERING) && !client.isPlayingAd
                manager.reportActualCastPlayback(actuallyPlaying,
                    status?.playerState == MediaStatus.PLAYER_STATE_BUFFERING,
                    receiverBookId = owner.takeIf { hasPosition },
                    receiverChapterIndex = chapterIndex.takeIf { hasPosition },
                    receiverPositionMs = status?.streamPosition?.takeIf { hasPosition })
                // #1751 — IDLE_REASON_ERROR is the receiver saying the bytes
                // were not playable. It used to be ignored: the session, the
                // proxy and its locks stayed up while nothing played. Hand
                // back to the phone with an explicit outcome instead.
                if (status != null && !client.isPlayingAd &&
                    isReceiverPlaybackError(ownMedia, status.playerState, status.idleReason)) {
                    if (!receiverErrorHandled) {
                        receiverErrorHandled = true
                        failReceiver()
                    }
                    return
                }
                if (ownMedia && status != null && !client.isPlayingAd &&
                    status.playerState == MediaStatus.PLAYER_STATE_IDLE && status.idleReason == MediaStatus.IDLE_REASON_FINISHED) {
                    val finishedItem = status.currentItemId to contentUrl!!
                    if (lastFinishedReceiverItem != finishedItem) {
                        lastFinishedReceiverItem = finishedItem
                        manager.reportActualCastCompletion(owner!!, chapterIndex!!,
                            receiverDurationMs = status.mediaInfo?.streamDuration ?: 0L,
                            receiverPositionMs = status.streamPosition)
                    }
                }
            }
        }
        receiverCallback = callback
        client.registerCallback(callback)
        // requestStatus sends no listening evidence; its received callback above does.
        client.requestStatus()
    }

    private fun clearReceiverObservation(preserveTerminalPosition: Boolean = false,
        resumingActiveSession: Boolean = false) {
        val client = receiverClient
        val callback = receiverCallback
        receiverClient = null
        receiverCallback = null
        if (client != null && callback != null) client.unregisterCallback(callback)
        if (resumingActiveSession) manager.resumeActualCastReceiverObservation()
        else manager.resetActualCastReceiverEvidence(preserveTerminalPosition)
    }

    /**
     * #1751 — the receiver reached IDLE with IDLE_REASON_ERROR: the bytes the
     * proxy served were not playable. End the cast with its own explicit
     * outcome (not a silent pause and not a dropped connection), tear down the
     * proxy/locks/session and hand playback back to the phone.
     */
    private fun failReceiver() {
        Log.w(TAG, "Receiver reported IDLE_REASON_ERROR — ending cast and handing back")
        endCasting(CastSessionOutcome.ERROR)
        runCatching { castContextOrNull()?.sessionManager?.endCurrentSession(true) }
    }

    private fun castUri(started: PlaybackProxy.Started, host: String, index: Int): String =
        "http://$host:${started.port}${started.pathPrefix}/ch$index"

    private fun mirrorFrom(player: Player) {
        if (player !== castPlayer) return
        val playing = runCatching { player.isPlaying }.getOrDefault(false)
        val buffering = runCatching { player.playbackState == Player.STATE_BUFFERING }.getOrDefault(false)
        val position = runCatching { player.currentPosition }.getOrDefault(0L).coerceAtLeast(0L)
        val duration = runCatching { player.duration }.getOrDefault(androidx.media3.common.C.TIME_UNSET)
        val index = runCatching { player.currentMediaItemIndex }.getOrDefault(
            manager.castSnapshot().currentChapterIndex
        )
        manager.mirrorCastState { state ->
            state.copy(
                isPlaying = playing,
                isBuffering = buffering,
                currentPositionMs = position,
                durationMs = duration.takeIf { it > 0 } ?: state.durationMs,
                currentChapterIndex = index.takeIf { it in state.chapters.indices } ?: state.currentChapterIndex
            )
        }
    }

    override fun play() {
        castPlayer?.play()
    }

    override fun pause() {
        castPlayer?.pause()
    }

    override fun stopAndClear() {
        if (!isActive) return
        // The old queue is being removed or replaced. A handback would prepare it again.
        endCasting(handBack = false)
        runCatching { castContextOrNull()?.sessionManager?.endCurrentSession(true) }
    }

    override fun seekTo(positionMs: Long) {
        castPlayer?.seekTo(positionMs)
    }

    override fun prepareChapter(chapterIndex: Int, startPositionMs: Long, autoPlay: Boolean) {
        val player = castPlayer ?: return
        if (player.currentMediaItemIndex == chapterIndex) {
            player.seekTo(startPositionMs)
        } else {
            player.seekTo(chapterIndex, startPositionMs)
        }
        if (autoPlay) player.play() else player.pause()
    }

    override fun setPlaybackSpeed(speed: Float) {
        castPlayer?.setPlaybackSpeed(speed)
    }

    override fun setVolume(volume: Float) {
        castPlayer?.volume = volume
    }

    @SuppressLint("WakelockTimeout")
    private fun acquireLocks() {
        try {
            val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "$TAG:cast").apply { acquire() }
        } catch (e: Exception) {
            Log.w(TAG, "wake lock unavailable", e)
        }
        try {
            val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            @Suppress("DEPRECATION")
            wifiLock = wm.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "$TAG:wifi")
                .apply { acquire() }
        } catch (e: Exception) {
            Log.w(TAG, "wifi lock unavailable", e)
        }
    }

    private fun releaseLocks() {
        try {
            wakeLock?.takeIf { it.isHeld }?.release()
        } catch (_: Exception) {}
        wakeLock = null
        try {
            wifiLock?.takeIf { it.isHeld }?.release()
        } catch (_: Exception) {}
        wifiLock = null
    }

    companion object {
        private const val TAG = "CastController"

        const val NO_STREAM_EXPLANATION =
            "Кастування поки потребує стрім-джерела: у цієї книги немає мережевої доріжки для приймача."
        const val NO_WIFI_EXPLANATION =
            "Кастування працює лише у Wi-Fi мережі разом із телевізором."
        const val PROXY_START_FAILED =
            "Не вдалося підняти проксі відтворення на телефоні."

        fun guessMimeType(url: String): String = CastMimeTypes.guess(url)

        /**
         * #1751 — [androidx.media3.cast.CastPlayer]'s default converter
         * requires a MIME type, but a YouTube watch URL has none: it is an
         * identity, not a file. The declaration is `audio/mp4` because the
         * resolver prefers progressive M4A AND [CastUpstream] refuses a
         * resolved stream of any other family — the receiver never gets bytes
         * the playlist would mislabel. Once bytes flow the proxy relays the
         * origin's own Content-Type first.
         */
        fun castMimeType(url: String): String = CastMimeTypes.forCast(url)
    }
}
