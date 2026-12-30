package com.slukhayka.audiobooks.player

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Process
import androidx.annotation.VisibleForTesting
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.Player
import androidx.media3.session.CacheBitmapLoader
import androidx.media3.session.CommandButton
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import com.slukhayka.audiobooks.App
import com.slukhayka.audiobooks.NotificationIntents
import com.slukhayka.audiobooks.R
import com.slukhayka.audiobooks.data.db.AudiobookEntity
import com.slukhayka.audiobooks.data.diagnostics.DiagnosticPlaybackService
import com.slukhayka.audiobooks.ui.displayAuthor
import com.slukhayka.audiobooks.ui.displayNarrator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Background playback host (audit CRITICAL finding PERF-002 / PERF-021:
 * "No foreground service / MediaSessionService — on Android 8+ (especially
 * 12+) background audio is killed within minutes").
 *
 * The service wraps the application-scoped player from [App.playerManager] in
 * a [MediaSession]. It deliberately does NOT own the player: the player lives
 * in [AudioPlayerManager] for the process lifetime, so the UI keeps driving it
 * directly (the existing `playerState` StateFlow remains the single source of
 * truth for Compose). Media3's `MediaSessionService` handles the rest:
 *
 *  - moves this service into the foreground and shows the media notification
 *    with transport controls when playback starts (`onUpdateNotification`);
 *  - handles Bluetooth/wired headset media buttons through the session;
 *  - exposes the session to Android Auto / lock-screen / Wear devices via the
 *    `androidx.media3.session.MediaSessionService` intent filter.
 *
 * Known trade-off (documented in docs/audits/...): because the player is not
 * owned by the service, an explicit "swipe app away" that kills the process
 * ends playback. The critical daily-use scenario — app backgrounded, screen
 * off, process alive — is fixed, because the foreground service keeps the
 * process alive for the whole listening session.
 */
class PlaybackService : MediaSessionService() {

    private var mediaSession: MediaSession? = null

    /**
     * #1710 test seam: a Robolectric test that exercises only the controller
     * gate injects a session built over an inert player, so it does not boot
     * ExoPlayer, Room and the rest of the application graph. Production leaves
     * this null and [onCreate] builds the real session around
     * [App.playerManager.player] exactly as before.
     */
    @VisibleForTesting
    internal var mediaSessionFactory: ((Context) -> MediaSession)? = null

    /**
     * MediaButtonReceiver starts this service with a legacy, session-less
     * ACTION_MEDIA_BUTTON intent; MediaSessionService then asks [onGetSession]
     * with Media3's synthetic legacy controller (UID -1).  The flag is true
     * only for the synchronous super call that performs that handshake, so a
     * third-party bind with UID -1 cannot use the same door.
     */
    private var legacyMediaButtonControllerAllowed = false

    // #805 — the resumption callback resolves the freshest progress row through
    // the database, so the session's future is completed off the session's
    // binder thread. Main.immediate keeps the player itself on the application
    // thread, like every other playback caller.
    private val resumeScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    override fun onCreate() {
        super.onCreate()
        App.instance.crashContextTracker.updatePlaybackService(DiagnosticPlaybackService.STARTED)
        val sessionActivity = PendingIntent.getActivity(
            this,
            /* requestCode = */ 0,
            // ADR-0052 §6 — the service (playback) notification's tap
            // opens the full player, not merely the app.
            NotificationIntents.openPlayer(this),
            PendingIntent.FLAG_IMMUTABLE
        )
        val localSessionPlayer by lazy {
            val manager = App.instance.playerManager
            sessionTransportPlayer(
                manager.player, { manager.play() }, manager::pause,
                previousChapter = manager::previousChapter,
                nextChapter = manager::nextChapter,
            )
        }
        mediaSession = mediaSessionFactory?.invoke(this)
            ?: MediaSession.Builder(this, localSessionPlayer)
                .setSessionActivity(sessionActivity)
                .setBitmapLoader(CacheBitmapLoader(SessionCoverBitmapLoader(this, resumeScope)))
                .setCallback(PlaybackResumptionCallback())
                .setCustomLayout(seekButtons())
                .build()
        if (mediaSessionFactory == null) {
            // ADR-0024 (#362): while a cast session is live, the CastPlayer owns
            // the session (notification + media buttons drive the RECEIVER); when
            // it ends, the local player takes back over. A null argument means
            // «restore local».
            App.instance.castController.sessionPlayerSwapper = { remoteOrNull ->
                mediaSession?.player = remoteOrNull ?: localSessionPlayer
            }
        }
    }

    /**
     * The service is exported for Media3's system-facing controller discovery
     * (notification shade, Bluetooth media buttons, Android Auto/Wear).  That
     * intent filter alone must not hand the session to every third-party app:
     * a [MediaSession] controller can read the queue/metadata and send
     * play/pause/seek commands.  Media3's default callback accepts every
     * controller, so the gate lives here, before the session is returned.
     *
     * Own process, known media controllers and system apps (which covers
     * SystemUI, Bluetooth and OEM variants of Auto/Wear) keep access; unknown
     * third-party UIDs receive null and cannot connect.
     */
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!isLegacyMediaButtonStart(intent)) return super.onStartCommand(intent, flags, startId)
        legacyMediaButtonControllerAllowed = true
        return try {
            super.onStartCommand(intent, flags, startId)
        } finally {
            legacyMediaButtonControllerAllowed = false
        }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? {
        val session = mediaSession ?: return null
        return if (isTrustedController(controllerInfo)) session else null
    }

    private fun isTrustedController(controllerInfo: MediaSession.ControllerInfo): Boolean =
        MediaControllerAccessPolicy.isTrusted(
            ownUid = Process.myUid(),
            callerUid = controllerInfo.uid,
            callerPackages = packageManager.getPackagesForUid(controllerInfo.uid)
                ?.toList()
                .orEmpty(),
            isSystemPackage = ::isSystemPackage,
            legacyMediaButtonController = legacyMediaButtonControllerAllowed,
        )

    private fun isSystemPackage(packageName: String): Boolean =
        try {
            packageManager.getApplicationInfo(packageName, 0).flags and
                ApplicationInfo.FLAG_SYSTEM != 0
        } catch (_: PackageManager.NameNotFoundException) {
            false
        }

    override fun onDestroy() {
        App.instance.crashContextTracker.updatePlaybackService(DiagnosticPlaybackService.STOPPED)
        resumeScope.cancel()
        // Release only the session; the shared player stays with App.playerManager.
        mediaSession?.run {
            release()
            mediaSession = null
        }
        super.onDestroy()
    }

    /**
     * #805 — media resumption.
     *
     * After the system kills the process, Media3 rebuilds this session around
     * the shared player, which is empty: a play command from the notification
     * shade then has nothing to resume, so the app showed «Не вдалося
     * відновити відтворення» and «Повторити» had nothing to retry.
     *
     * Media3 asks the app for the queue through this callback. The load rides
     * the SAME path the widget and the in-app «Продовжити слухати» tile use
     * ([PlaybackResume]), so the manager's state — book, chapters, position,
     * heal budget, progress saving — stays coherent; handing Media3 raw media
     * items would leave `playerState` empty. The values handed back are built by
     * [PlaybackResume], which is unit-tested without a live session.
     *
     * The returned items are what the manager just put on the player; Media3
     * sets them again for the resumption, and that second prepare is the price
     * of letting the manager own the queue.
     */
    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    private fun seekButtons(): List<CommandButton> = listOf(
        CommandButton.Builder()
            .setSessionCommand(rewindCommand)
            .setDisplayName(getString(R.string.media_seek_back))
            .setIconResId(R.drawable.ic_media_rewind)
            .build(),
        CommandButton.Builder()
            .setSessionCommand(forwardCommand)
            .setDisplayName(getString(R.string.media_seek_forward))
            .setIconResId(R.drawable.ic_forward_10)
            .build(),
    )

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    private inner class PlaybackResumptionCallback : MediaSession.Callback {
        override fun onConnect(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
        ): MediaSession.ConnectionResult {
            if (!session.isMediaNotificationController(controller)) {
                return super.onConnect(session, controller)
            }
            return MediaSession.ConnectionResult.AcceptedResultBuilder(session)
                .setAvailableSessionCommands(
                    MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS.buildUpon()
                        .add(rewindCommand)
                        .add(forwardCommand)
                        .build()
                )
                .build()
        }

        override fun onCustomCommand(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
            customCommand: SessionCommand,
            args: Bundle,
        ): ListenableFuture<SessionResult> {
            val manager = App.instance.playerManager
            when (customCommand) {
                rewindCommand -> manager.skipBackward()
                forwardCommand -> manager.skipForward()
                else -> return super.onCustomCommand(session, controller, customCommand, args)
            }
            return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
        }

        override fun onPlaybackResumption(
            session: MediaSession,
            controller: MediaSession.ControllerInfo
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
            val result = SettableFuture.create<MediaSession.MediaItemsWithStartPosition>()
            resumeScope.launch {
                result.set(
                    PlaybackResume.itemsFor(
                        playerManager = App.instance.playerManager,
                        libraryEntries = App.instance.libraryEntries,
                        playableFor = { bookId -> App.instance.sourceCatalog.getPlayableChapters(bookId) },
                        player = session.player
                    )
                )
            }
            return result
        }
    }

    companion object {
        private val rewindCommand = SessionCommand("slukhayka.rewind", Bundle.EMPTY)
        private val forwardCommand = SessionCommand("slukhayka.forward", Bundle.EMPTY)


        /**
         * Intent that starts this service and makes Media3 attach the session
         * (the default `onStartCommand` treats `Intent.ACTION_PLAY` as a media
         * action and calls `onGetSession` + `addSession`).
         */
        fun playIntent(context: Context): Intent =
            Intent(context, PlaybackService::class.java)
                // Legacy media action Media3's DefaultActionFactory recognizes
                // (it routes the intent to onGetSession + attaches the session).
                .setAction("android.intent.action.PLAY")
    }
}

/**
 * Controller admission policy for [PlaybackService].
 *
 * Pure for JVM tests: the service supplies the caller UID, the packages that
 * UID owns and the system-app predicate.  A UID that owns any system package
 * is accepted because OEM media controllers (SystemUI, Bluetooth, Auto, Wear)
 * are pre-installed and their package names vary between devices.
 */
internal object MediaControllerAccessPolicy {

    private val KNOWN_MEDIA_CONTROLLERS = setOf(
        "com.android.systemui",
        "com.android.bluetooth",
        "com.google.android.projection.gearhead",
        "com.google.android.wearable.app",
        "com.google.android.googlequicksearchbox",
    )

    const val LEGACY_CONTROLLER_UID: Int = -1

    fun isTrusted(
        ownUid: Int,
        callerUid: Int,
        callerPackages: List<String>,
        isSystemPackage: (String) -> Boolean,
        legacyMediaButtonController: Boolean = false,
    ): Boolean {
        if (callerUid == ownUid) return true
        if (legacyMediaButtonController && callerUid == LEGACY_CONTROLLER_UID) return true
        return callerPackages.any { packageName ->
            packageName in KNOWN_MEDIA_CONTROLLERS || isSystemPackage(packageName)
        }
    }
}

/**
 * MediaButtonReceiver delivers the legacy media-button handshake as an
 * ACTION_MEDIA_BUTTON intent with **no data URI**.  The same action with a
 * session URI is the notification-transport path, which MediaSessionService
 * resolves without calling [PlaybackService.onGetSession].
 */
internal fun isLegacyMediaButtonStart(intent: Intent?): Boolean =
    intent?.action == Intent.ACTION_MEDIA_BUTTON && intent.data == null

/** Keep external transport intent in the manager without classifying engine callbacks. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal fun sessionTransportPlayer(
    player: Player,
    play: () -> Unit,
    pause: () -> Unit,
    previousChapter: (() -> Unit)? = null,
    nextChapter: (() -> Unit)? = null,
): Player = object : ForwardingPlayer(player) {
    private val sessionListeners = mutableMapOf<Player.Listener, Player.Listener>()

    private fun Player.Commands.withChapterCommands(): Player.Commands = buildUpon()
        .addIf(Player.COMMAND_SEEK_TO_PREVIOUS, previousChapter != null)
        .addIf(Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM, previousChapter != null)
        .addIf(Player.COMMAND_SEEK_TO_NEXT, nextChapter != null)
        .addIf(Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM, nextChapter != null)
        .build()

    override fun getAvailableCommands(): Player.Commands =
        super.getAvailableCommands().withChapterCommands()

    override fun isCommandAvailable(command: Int): Boolean = availableCommands.contains(command)

    override fun addListener(listener: Player.Listener) {
        val sessionListener = sessionListeners.getOrPut(listener) {
            // Kotlin interface delegation leaves Media3's Java-default callbacks as no-ops.
            // Forward every event so the session follows the live engine after creation.
            object : Player.Listener {
                override fun onAvailableCommandsChanged(availableCommands: Player.Commands) {
                    listener.onAvailableCommandsChanged(availableCommands.withChapterCommands())
                }

                override fun onEvents(player: Player, events: Player.Events) =
                    listener.onEvents(player, events)

                override fun onTimelineChanged(timeline: androidx.media3.common.Timeline, reason: Int) =
                    listener.onTimelineChanged(timeline, reason)

                override fun onMediaItemTransition(mediaItem: androidx.media3.common.MediaItem?, reason: Int) =
                    listener.onMediaItemTransition(mediaItem, reason)

                override fun onTracksChanged(tracks: androidx.media3.common.Tracks) =
                    listener.onTracksChanged(tracks)

                override fun onMediaMetadataChanged(metadata: androidx.media3.common.MediaMetadata) =
                    listener.onMediaMetadataChanged(metadata)

                override fun onPlaylistMetadataChanged(metadata: androidx.media3.common.MediaMetadata) =
                    listener.onPlaylistMetadataChanged(metadata)

                override fun onIsLoadingChanged(isLoading: Boolean) =
                    listener.onIsLoadingChanged(isLoading)

                override fun onLoadingChanged(isLoading: Boolean) =
                    listener.onLoadingChanged(isLoading)

                override fun onTrackSelectionParametersChanged(parameters: androidx.media3.common.TrackSelectionParameters) =
                    listener.onTrackSelectionParametersChanged(parameters)

                override fun onPlayerStateChanged(playWhenReady: Boolean, playbackState: Int) =
                    listener.onPlayerStateChanged(playWhenReady, playbackState)

                override fun onPlaybackStateChanged(playbackState: Int) =
                    listener.onPlaybackStateChanged(playbackState)

                override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) =
                    listener.onPlayWhenReadyChanged(playWhenReady, reason)

                override fun onPlaybackSuppressionReasonChanged(reason: Int) =
                    listener.onPlaybackSuppressionReasonChanged(reason)

                override fun onIsPlayingChanged(isPlaying: Boolean) =
                    listener.onIsPlayingChanged(isPlaying)

                override fun onRepeatModeChanged(repeatMode: Int) =
                    listener.onRepeatModeChanged(repeatMode)

                override fun onShuffleModeEnabledChanged(enabled: Boolean) =
                    listener.onShuffleModeEnabledChanged(enabled)

                override fun onPlayerError(error: androidx.media3.common.PlaybackException) =
                    listener.onPlayerError(error)

                override fun onPlayerErrorChanged(error: androidx.media3.common.PlaybackException?) =
                    listener.onPlayerErrorChanged(error)

                override fun onPositionDiscontinuity(reason: Int) =
                    listener.onPositionDiscontinuity(reason)

                override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) =
                    listener.onPositionDiscontinuity(oldPosition, newPosition, reason)

                override fun onPlaybackParametersChanged(parameters: androidx.media3.common.PlaybackParameters) =
                    listener.onPlaybackParametersChanged(parameters)

                override fun onSeekBackIncrementChanged(increment: Long) =
                    listener.onSeekBackIncrementChanged(increment)

                override fun onSeekForwardIncrementChanged(increment: Long) =
                    listener.onSeekForwardIncrementChanged(increment)

                override fun onMaxSeekToPreviousPositionChanged(position: Long) =
                    listener.onMaxSeekToPreviousPositionChanged(position)

                override fun onAudioSessionIdChanged(audioSessionId: Int) =
                    listener.onAudioSessionIdChanged(audioSessionId)

                override fun onAudioAttributesChanged(attributes: androidx.media3.common.AudioAttributes) =
                    listener.onAudioAttributesChanged(attributes)

                override fun onVolumeChanged(volume: Float) =
                    listener.onVolumeChanged(volume)

                override fun onSkipSilenceEnabledChanged(enabled: Boolean) =
                    listener.onSkipSilenceEnabledChanged(enabled)

                override fun onDeviceInfoChanged(deviceInfo: androidx.media3.common.DeviceInfo) =
                    listener.onDeviceInfoChanged(deviceInfo)

                override fun onDeviceVolumeChanged(volume: Int, muted: Boolean) =
                    listener.onDeviceVolumeChanged(volume, muted)

                override fun onVideoSizeChanged(videoSize: androidx.media3.common.VideoSize) =
                    listener.onVideoSizeChanged(videoSize)

                override fun onSurfaceSizeChanged(width: Int, height: Int) =
                    listener.onSurfaceSizeChanged(width, height)

                override fun onRenderedFirstFrame() =
                    listener.onRenderedFirstFrame()

                override fun onCues(cues: List<androidx.media3.common.text.Cue>) =
                    listener.onCues(cues)

                override fun onCues(cueGroup: androidx.media3.common.text.CueGroup) =
                    listener.onCues(cueGroup)

                override fun onMetadata(metadata: androidx.media3.common.Metadata) =
                    listener.onMetadata(metadata)
            }
        }
        super.addListener(sessionListener)
    }

    override fun removeListener(listener: Player.Listener) {
        sessionListeners.remove(listener)?.let { super.removeListener(it) }
    }

    override fun seekToPrevious() = previousChapter?.invoke() ?: super.seekToPrevious()

    override fun seekToPreviousMediaItem() =
        previousChapter?.invoke() ?: super.seekToPreviousMediaItem()

    override fun seekToNext() = nextChapter?.invoke() ?: super.seekToNext()

    override fun seekToNextMediaItem() = nextChapter?.invoke() ?: super.seekToNextMediaItem()

    override fun play() = play.invoke()

    override fun pause() = pause.invoke()

    override fun setPlayWhenReady(playWhenReady: Boolean) {
        if (playWhenReady) play.invoke() else pause.invoke()
    }
}

/** Android renders the artist field as the subtitle of its media card. */
internal fun AudiobookEntity.mediaSessionArtist(): String =
    listOf(displayAuthor.trim(), displayNarrator.trim()).filter(String::isNotEmpty).distinct()
        .joinToString(" · ").ifEmpty { title }
