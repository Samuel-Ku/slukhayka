package com.slukhayka.audiobooks.data.downloads

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * #2062 — the listener's opt-in for downloading only the next chapter of the
 * current narration over Wi-Fi. Off by default; local only, never synced.
 * SharedPreferences — the same tiny-prefs idiom as the other local stores.
 */
class NextChapterDownloadPrefs(context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    private val _enabled = MutableStateFlow(prefs.getBoolean(KEY_ENABLED, false))
    val enabled: StateFlow<Boolean> = _enabled.asStateFlow()

    fun setEnabled(value: Boolean) {
        if (_enabled.value == value) return
        prefs.edit().putBoolean(KEY_ENABLED, value).apply()
        _enabled.value = value
    }

    private companion object {
        const val FILE = "next_chapter_download_prefs"
        const val KEY_ENABLED = "next_chapter_wifi_enabled"
    }
}
