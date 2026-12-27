package com.slukhayka.audiobooks.data.listening

import android.content.Context

/**
 * ADR-0051 (spec-43 T6) — what this device already knows about the cloud's
 * listening_state documents, per listener uid and Edition: the newest server
 * timestamp it has SEEN (pull-applied or pushed) and the last push attempt's wall-clock mark
 * (pacing only — never arbitration). Small prefs ledger; no schema impact on
 * the Room Listening State.
 */
interface ProgressSyncLedger {
    fun lastSyncedServerMs(uid: String, editionId: String): Long?
    fun recordSyncedServerMs(uid: String, editionId: String, serverMs: Long)
    fun lastPushAttemptMs(uid: String, editionId: String): Long?
    fun recordPushAttempt(uid: String, editionId: String, atMs: Long)
}

private fun progressSyncLedgerKey(uid: String, editionId: String): String =
    "account:${uid.length}:$uid:$editionId"

class SharedPreferencesProgressSyncLedger(context: Context) : ProgressSyncLedger {

    private val prefs = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    override fun lastSyncedServerMs(uid: String, editionId: String): Long? =
        prefs.getLong("account_synced_${progressSyncLedgerKey(uid, editionId)}", -1L).takeIf { it >= 0L }

    override fun recordSyncedServerMs(uid: String, editionId: String, serverMs: Long) {
        prefs.edit().putLong("account_synced_${progressSyncLedgerKey(uid, editionId)}", serverMs).apply()
    }

    override fun lastPushAttemptMs(uid: String, editionId: String): Long? =
        prefs.getLong("account_attempt_${progressSyncLedgerKey(uid, editionId)}", -1L).takeIf { it >= 0L }

    override fun recordPushAttempt(uid: String, editionId: String, atMs: Long) {
        prefs.edit().putLong("account_attempt_${progressSyncLedgerKey(uid, editionId)}", atMs).apply()
    }

    private companion object {
        const val FILE = "progress_sync_ledger"
    }
}
