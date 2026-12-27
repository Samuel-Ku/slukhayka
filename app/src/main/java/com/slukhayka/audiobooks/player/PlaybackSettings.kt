package com.slukhayka.audiobooks.player

import android.content.Context

/**
 * App-level playback preferences (wayfinder #26): the global default playback
 * speed, applied to books that have no per-book speed saved. Backed by
 * [android.content.SharedPreferences] so the choice survives restarts.
 */
class PlaybackSettings(context: Context) {

    private val prefs = context.applicationContext
        .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    var defaultSpeed: Float
        get() = prefs.getFloat(KEY_DEFAULT_SPEED, 1.0f)
        set(value) {
            prefs.edit().putFloat(KEY_DEFAULT_SPEED, value).apply()
        }

    fun audioEffects(editionId: String): EditionAudioEffects = EditionAudioEffects(
        prefs.getBoolean("edition_boost:$editionId", false),
        prefs.getBoolean("edition_silence:$editionId", false),
    )

    fun setAudioEffects(editionId: String, effects: EditionAudioEffects) {
        require(editionId.isNotBlank())
        prefs.edit().putBoolean("edition_boost:$editionId", effects.volumeBoost)
            .putBoolean("edition_silence:$editionId", effects.skipSilence).apply()
    }

    /** Explicit local cleanup; no account or cloud owns these device playback preferences. */
    fun clearEditionAudioEffects() {
        val edit = prefs.edit()
        prefs.all.keys.filter { it.startsWith("edition_boost:") || it.startsWith("edition_silence:") }
            .forEach { edit.remove(it) }
        edit.apply()
    }

    companion object {
        private const val PREFS_NAME = "playback_settings"
        private const val KEY_DEFAULT_SPEED = "default_speed"
    }
}
