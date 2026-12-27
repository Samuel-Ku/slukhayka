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
    /** Null for old millisecond-only marks: they cannot prove an exact cloud revision. */
    fun exactRevision(uid: String, editionId: String): ProgressRevision? = null
    fun recordExactRevision(uid: String, editionId: String, revision: ProgressRevision) {
        recordSyncedServerMs(uid, editionId, revision.millis)
    }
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
        synchronized(prefs) {
            val previous = lastSyncedServerMs(uid, editionId)
            if (previous != null && serverMs < previous) return
            val key = progressSyncLedgerKey(uid, editionId)
            prefs.edit().putLong("account_synced_$key", serverMs)
                .remove("account_revision_$key").apply()
        }
    }

    override fun exactRevision(uid: String, editionId: String): ProgressRevision? {
        // One preference value keeps timestamp and payload proof together on reads.
        val encoded = prefs.getString("account_revision_${progressSyncLedgerKey(uid, editionId)}", null)
            ?: return null
        val parts = encoded.split(':', limit = 3)
        if (parts.size != 3 || parts[2].isBlank()) return null
        val seconds = parts[0].toLongOrNull() ?: return null
        val nanos = parts[1].toIntOrNull()?.takeIf { it in 0..999_999_999 } ?: return null
        return ProgressRevision(seconds, nanos, parts[2])
    }

    override fun recordExactRevision(uid: String, editionId: String, revision: ProgressRevision) {
        synchronized(prefs) {
            val previous = exactRevision(uid, editionId)
            val legacyMs = lastSyncedServerMs(uid, editionId)
            if (previous != null && revision < previous) return
            if (previous == null && legacyMs != null && revision.millis < legacyMs) return
            val key = progressSyncLedgerKey(uid, editionId)
            val editor = prefs.edit().putLong("account_synced_$key", revision.millis)
            if (revision.fingerprint.isBlank()) {
                editor.remove("account_revision_$key")
            } else {
                editor.putString("account_revision_$key", "${revision.seconds}:${revision.nanos}:${revision.fingerprint}")
            }
            editor.apply()
        }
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
