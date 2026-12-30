package com.slukhayka.audiobooks.data.listening

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class, sdk = [36])
class ProgressSyncSettingsStoreTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Before
    fun clearPreferences() {
        context.getSharedPreferences("progress_sync_settings", Context.MODE_PRIVATE)
            .edit().clear().commit()
    }

    @Test
    fun `no recorded consent leaves sync off`() {
        assertFalse(ProgressSyncSettingsStore(context).enabled.value)
    }

    @Test
    fun `explicit opt in survives reopening`() {
        ProgressSyncSettingsStore(context).setEnabled(true)
        assertTrue(ProgressSyncSettingsStore(context).enabled.value)
    }

    @Test
    fun `explicit opt out survives reopening`() {
        ProgressSyncSettingsStore(context).apply {
            setEnabled(true)
            setEnabled(false)
        }
        assertFalse(ProgressSyncSettingsStore(context).enabled.value)
    }
}
