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
@Config(application = android.app.Application::class, sdk = [36])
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

    @Test
    fun `exact nanosecond revision and payload proof survive recreation scoped to account and edition`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.getSharedPreferences("progress_sync_ledger", Context.MODE_PRIVATE).edit().clear().commit()
        val ledger = SharedPreferencesProgressSyncLedger(context)
        val first = ProgressRevision(12L, 345_000_001, "a".repeat(64))
        val sameMillisNewer = ProgressRevision(12L, 345_999_999, "b".repeat(64))
        ledger.recordExactRevision("a:b", "c", first)
        ledger.recordExactRevision("a", "b:c", sameMillisNewer)
        val recreated = SharedPreferencesProgressSyncLedger(context)
        assertEquals(first, recreated.exactRevision("a:b", "c"))
        assertEquals(sameMillisNewer, recreated.exactRevision("a", "b:c"))
        assertEquals(12_345L, recreated.lastSyncedServerMs("a:b", "c"))
        assertEquals(12_345L, recreated.lastSyncedServerMs("a", "b:c"))
        assertNull(recreated.exactRevision("a:b", "other"))
        assertNull(recreated.exactRevision("other", "c"))
        val changedPayload = first.copy(fingerprint = "c".repeat(64))
        ledger.recordExactRevision("a:b", "c", changedPayload)
        assertEquals(changedPayload, recreated.exactRevision("a:b", "c"))
    }

    @Test
    fun `millisecond legacy write cannot leave an older exact revision as proof`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.getSharedPreferences("progress_sync_ledger", Context.MODE_PRIVATE).edit().clear().commit()
        val ledger = SharedPreferencesProgressSyncLedger(context)
        ledger.recordSyncedServerMs("a", "ed", 12_345L)
        assertNull(ledger.exactRevision("a", "ed"))
        ledger.recordExactRevision("a", "ed", ProgressRevision(12L, 345_000_001, "a".repeat(64)))
        ledger.recordSyncedServerMs("a", "ed", 12_345L)
        assertNull(SharedPreferencesProgressSyncLedger(context).exactRevision("a", "ed"))
        assertEquals(12_345L, ledger.lastSyncedServerMs("a", "ed"))
    }

    @Test
    fun `missing payload proof and malformed persisted revision remain unknown`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = context.getSharedPreferences("progress_sync_ledger", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        val ledger = SharedPreferencesProgressSyncLedger(context)
        ledger.recordExactRevision("a", "ed", ProgressRevision(12L, 345_000_001, "a".repeat(64)))
        ledger.recordExactRevision("a", "ed", ProgressRevision(12L, 345_000_001))
        assertNull(ledger.exactRevision("a", "ed"))
        for (invalid in listOf("12:1000000000:proof", "bad:1:proof", "12:1:", "12:1")) {
            prefs.edit().putString("account_revision_account:1:a:ed", invalid).commit()
            assertNull(ledger.exactRevision("a", "ed"))
        }
    }


    @Test
    fun `late exact acknowledgement cannot roll back a newer exact or legacy watermark`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.getSharedPreferences("progress_sync_ledger", Context.MODE_PRIVATE).edit().clear().commit()
        val first = SharedPreferencesProgressSyncLedger(context)
        val second = SharedPreferencesProgressSyncLedger(context)
        val newer = ProgressRevision(12L, 345_999_999, "b".repeat(64))
        val older = ProgressRevision(12L, 345_000_001, "a".repeat(64))
        first.recordExactRevision("a", "ed", newer)
        second.recordExactRevision("a", "ed", older)
        assertEquals(newer, first.exactRevision("a", "ed"))
        first.recordSyncedServerMs("a", "ed", 13_000L)
        second.recordExactRevision("a", "ed", newer)
        assertNull(first.exactRevision("a", "ed"))
        assertEquals(13_000L, second.lastSyncedServerMs("a", "ed"))
    }

}
