package com.slukhayka.audiobooks.data.listening

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ProgressSyncLedgerTest {
    @Test
    fun `unattributed legacy marks are ignored and scoped marks survive recreation`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = context.getSharedPreferences("progress_sync_ledger", Context.MODE_PRIVATE)
        prefs.edit().clear().putLong("synced_ed-1", 999_999L)
            .putLong("attempt_ed-1", 999_999L).commit()
        val ledger = SharedPreferencesProgressSyncLedger(context)
        assertNull(ledger.lastSyncedServerMs("a", "ed-1"))
        assertNull(ledger.lastPushAttemptMs("a", "ed-1"))
        ledger.recordSyncedServerMs("a", "ed-1", 10L)
        ledger.recordPushAttempt("a", "ed-1", 20L)
        ledger.recordSyncedServerMs("b", "ed-1", 30L)
        ledger.recordPushAttempt("b", "ed-1", 40L)
        val recreated = SharedPreferencesProgressSyncLedger(context)
        assertEquals(10L, recreated.lastSyncedServerMs("a", "ed-1"))
        assertEquals(20L, recreated.lastPushAttemptMs("a", "ed-1"))
        assertEquals(30L, recreated.lastSyncedServerMs("b", "ed-1"))
        assertEquals(40L, recreated.lastPushAttemptMs("b", "ed-1"))
        assertNull(recreated.lastSyncedServerMs("a", "ed-2"))
        assertNull(recreated.lastPushAttemptMs("a", "ed-2"))
        assertEquals(999_999L, prefs.getLong("synced_ed-1", -1L))
    }

    @Test
    fun `uid and edition delimiters cannot collide`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.getSharedPreferences("progress_sync_ledger", Context.MODE_PRIVATE).edit().clear().commit()
        val ledger = SharedPreferencesProgressSyncLedger(context)
        ledger.recordSyncedServerMs("a:b", "c", 10L)
        ledger.recordSyncedServerMs("a", "b:c", 20L)
        assertEquals(10L, ledger.lastSyncedServerMs("a:b", "c"))
        assertEquals(20L, ledger.lastSyncedServerMs("a", "b:c"))
    }
}
