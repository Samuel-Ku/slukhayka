package com.slukhayka.audiobooks.player

import android.media.audiofx.LoudnessEnhancer
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer

/** Opt-in preferences; unsupported outputs keep the choice without claiming an applied effect. */
data class EditionAudioEffects(val volumeBoost: Boolean = false, val skipSilence: Boolean = false)

data class AppliedAudioEffects(val volumeBoost: Boolean = false, val skipSilence: Boolean = false)

/** Local output seam. Cast does not receive Android audio-session effects. */
interface PlaybackAudioEffects {
    fun apply(player: Player, settings: EditionAudioEffects): AppliedAudioEffects
    fun release()
}

@androidx.annotation.OptIn(UnstableApi::class)
internal class LocalPlaybackAudioEffects : PlaybackAudioEffects {
    private var localPlayer: ExoPlayer? = null
    private var enhancer: LoudnessEnhancer? = null
    private var sessionId: Int? = null

    override fun apply(player: Player, settings: EditionAudioEffects): AppliedAudioEffects {
        val exo = player as? ExoPlayer ?: run { release(); return AppliedAudioEffects() }
        if (localPlayer !== exo) release()
        localPlayer = exo
        val silence = runCatching { exo.skipSilenceEnabled = settings.skipSilence; exo.skipSilenceEnabled }.getOrDefault(false)
        val session = exo.audioSessionId.takeIf { it > 0 }
        if (!settings.volumeBoost || session == null || session != sessionId) releaseEnhancer()
        val boost = if (settings.volumeBoost && session != null) runCatching {
            if (enhancer == null) {
                val effect = LoudnessEnhancer(session)
                // Own it before configuring so any failure still releases the session resource.
                enhancer = effect
                sessionId = session
                effect.setTargetGain(600)
            }
            check(enhancer!!.setEnabled(true) == android.media.audiofx.AudioEffect.SUCCESS)
            enhancer!!.enabled
        }.getOrElse { releaseEnhancer(); false } else false
        return AppliedAudioEffects(boost, silence)
    }

    override fun release() {
        val previousPlayer = localPlayer
        localPlayer = null
        runCatching { previousPlayer?.skipSilenceEnabled = false }
        releaseEnhancer()
    }

    private fun releaseEnhancer() {
        val previous = enhancer
        enhancer = null
        sessionId = null
        runCatching { previous?.release() }
    }
}
