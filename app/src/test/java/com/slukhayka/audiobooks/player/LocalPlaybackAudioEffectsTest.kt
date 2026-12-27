package com.slukhayka.audiobooks.player

import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import org.junit.Assert.*
import org.junit.Test
import java.lang.reflect.Proxy

@androidx.annotation.OptIn(UnstableApi::class)
class LocalPlaybackAudioEffectsTest {
    private class Output {
        var silence = false
        val player: ExoPlayer = Proxy.newProxyInstance(ExoPlayer::class.java.classLoader,
            arrayOf(ExoPlayer::class.java)) { _, method, args ->
            when (method.name) {
                "setSkipSilenceEnabled" -> { silence = args!![0] as Boolean; null }
                "getSkipSilenceEnabled" -> silence
                "getAudioSessionId" -> 0 // No device session: never construct a global audio effect.
                else -> error("Unexpected output call ${method.name}")
            }
        } as ExoPlayer
    }

    @Test fun `real adapter applies Exo silence opt in and releases it without a device audio session`() {
        val output = Output()
        val controller = LocalPlaybackAudioEffects()
        assertEquals(AppliedAudioEffects(), controller.apply(output.player, EditionAudioEffects()))
        assertFalse(output.silence)
        assertEquals(AppliedAudioEffects(false, true),
            controller.apply(output.player, EditionAudioEffects(volumeBoost = true, skipSilence = true)))
        assertTrue(output.silence)
        controller.release()
        assertFalse(output.silence)
        controller.release()
    }

    @Test fun `changing local output releases silence processing on the old player`() {
        val first = Output()
        val second = Output()
        val controller = LocalPlaybackAudioEffects()
        controller.apply(first.player, EditionAudioEffects(skipSilence = true))
        controller.apply(second.player, EditionAudioEffects())
        assertFalse(first.silence)
        assertFalse(second.silence)
        controller.release()
    }
}
