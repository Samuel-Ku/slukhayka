package com.slukhayka.audiobooks.data.metadata

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONObject

/** Device-local evidence only. No Firebase writes, audio addresses or credentials are required. */
class SourceContentAssessmentStore(context: Context) : SourceContentAssessmentLookup {
    private val prefs = context.applicationContext.getSharedPreferences("source_content_assessments", Context.MODE_PRIVATE)
    data class Recheck internal constructor(val sourceId: String, val editionId: String, internal val revision: Long)
    private fun key(sourceId: String, editionId: String) = "${sourceId.length}:$sourceId:$editionId"

    override fun get(sourceId: String, editionId: String): SourceContentAssessment? = synchronized(prefs) {
        read(key(sourceId, editionId))?.takeIf { it.sourceId == sourceId && it.editionId == editionId }
    }

    private fun read(key: String): SourceContentAssessment? = runCatching {
        val raw = prefs.getString(key, null) ?: return null
        val row = JSONObject(raw)
        SourceContentAssessment(row.getString("source"), row.getString("edition"),
            SourceContentFinding.valueOf(row.getString("finding")),
            SourceContentConfidence.valueOf(row.getString("confidence")), row.getLong("at"), row.getString("evidence"))
    }.getOrNull()

    /** A complaint is suspicion. It cannot clear a previously confirmed mismatch. */
    fun report(sourceId: String, editionId: String, finding: SourceContentFinding, at: Long, evidence: String) = synchronized(prefs) {
        val row = SourceContentAssessment(sourceId, editionId, finding, SourceContentConfidence.SUSPECTED, at, evidence)
        val key = key(sourceId, editionId)
        val previous = read(key)
        if (previous != null && (previous.confirmedMismatch || previous.checkedAtMillis > at)) return@synchronized
        save(key, row, prefs.getLong("revision:$key", 0L) + 1L)
    }

    /** Starting a recheck retains the existing finding until new evidence completes it. */
    fun beginRecheck(sourceId: String, editionId: String): Recheck = synchronized(prefs) {
        require(sourceId.isNotBlank() && editionId.isNotBlank())
        val key = key(sourceId, editionId)
        val revision = prefs.getLong("revision:$key", 0L) + 1L
        check(prefs.edit().putLong("revision:$key", revision).commit())
        Recheck(sourceId, editionId, revision)
    }

    /** Only the current request for the exact source/Edition may publish its reviewed evidence. */
    fun complete(recheck: Recheck, assessment: SourceContentAssessment): Boolean = synchronized(prefs) {
        if (assessment.sourceId != recheck.sourceId || assessment.editionId != recheck.editionId) return@synchronized false
        val key = key(recheck.sourceId, recheck.editionId)
        if (prefs.getLong("revision:$key", 0L) != recheck.revision) return@synchronized false
        if ((read(key)?.checkedAtMillis ?: -1L) > assessment.checkedAtMillis) return@synchronized false
        save(key, assessment, recheck.revision + 1L)
        true
    }

    /**
     * Confirms a recheck only from explicit heard evidence supplied by the
     * listener. Transport and structural checks use their own SUSPECTED-only
     * path and can never reach CONFIRMED through this door.
     */
    fun completeAfterListening(
        recheck: Recheck,
        finding: SourceContentFinding,
        heardEvidence: String,
        at: Long
    ): Boolean {
        if (heardEvidence.isBlank()) return false
        return complete(
            recheck,
            SourceContentAssessment(
                sourceId = recheck.sourceId,
                editionId = recheck.editionId,
                finding = finding,
                confidence = SourceContentConfidence.CONFIRMED,
                checkedAtMillis = at,
                evidence = heardEvidence
            )
        )
    }

    internal fun automaticCheckpoint(sourceId: String, editionId: String): Recheck = synchronized(prefs) {
        Recheck(sourceId, editionId, prefs.getLong("revision:${key(sourceId, editionId)}", 0L))
    }

    internal fun isAutomatic(sourceId: String, editionId: String): Boolean = synchronized(prefs) {
        prefs.getBoolean("automatic:${key(sourceId, editionId)}", false)
    }

    /** Structural checks may change only their own suspicion, never a person's finding. */
    internal fun recordAutomatic(checkpoint: Recheck, reason: ProfileRecheckReason?, at: Long): Boolean = synchronized(prefs) {
        val key = key(checkpoint.sourceId, checkpoint.editionId)
        if (prefs.getLong("revision:$key", 0L) != checkpoint.revision) return@synchronized false
        val previous = read(key)
        // A successful structure check has nothing to clear for an unreported
        // profile, and must preserve a manual verdict that allows playback.
        if (reason == null && (previous == null || !prefs.getBoolean("automatic:$key", false))) {
            return@synchronized previous == null || (!previous.confirmedMismatch && !previous.needsRecheck)
        }
        if (previous != null && (!prefs.getBoolean("automatic:$key", false) ||
            previous.confidence != SourceContentConfidence.SUSPECTED || previous.checkedAtMillis > at)) return@synchronized false
        if (reason == null) {
            check(prefs.edit().remove(key).remove("automatic:$key")
                .putLong("revision:$key", checkpoint.revision + 1L).commit())
        } else {
            val finding = when (reason) {
                ProfileRecheckReason.DUPLICATE_AUDIO -> SourceContentFinding.DUPLICATE_AUDIO
                ProfileRecheckReason.MISSING_CHAPTER -> SourceContentFinding.MISSING_CHAPTER
            }
            save(key, SourceContentAssessment(checkpoint.sourceId, checkpoint.editionId, finding,
                SourceContentConfidence.SUSPECTED, at, "Automatic profile structure check: ${reason.name}"),
                checkpoint.revision + 1L, automatic = true)
        }
        true
    }

    private fun save(key: String, row: SourceContentAssessment, revision: Long, automatic: Boolean = false) {
        val json = JSONObject().put("source", row.sourceId).put("edition", row.editionId)
            .put("finding", row.finding.name).put("confidence", row.confidence.name)
            .put("at", row.checkedAtMillis).put("evidence", row.evidence)
        check(prefs.edit().putString(key, json.toString()).putLong("revision:$key", revision).putBoolean("automatic:$key", automatic).commit())
    }
}
