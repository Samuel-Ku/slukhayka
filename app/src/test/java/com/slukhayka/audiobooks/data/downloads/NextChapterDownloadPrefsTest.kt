package com.slukhayka.audiobooks.data.downloads

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** #2062 — voluntary next-chapter auto-download is off until opted in, and survives restart. */
@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class, sdk = [36])
class NextChapterDownloadPrefsTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    @Before
    fun clearPrefs() {
        context.getSharedPreferences("next_chapter_download_prefs", Context.MODE_PRIVATE)
            .edit().clear().commit()
    }

    @Test
    fun `no recorded choice leaves auto download off`() {
        assertFalse(NextChapterDownloadPrefs(context).enabled.value)
    }

    @Test
    fun `explicit opt in survives reopening`() {
        NextChapterDownloadPrefs(context).setEnabled(true)
        assertTrue(NextChapterDownloadPrefs(context).enabled.value)
    }

    @Test
    fun `explicit opt out survives reopening`() {
        NextChapterDownloadPrefs(context).apply {
            setEnabled(true)
            setEnabled(false)
        }
        assertFalse(NextChapterDownloadPrefs(context).enabled.value)
    }
}
