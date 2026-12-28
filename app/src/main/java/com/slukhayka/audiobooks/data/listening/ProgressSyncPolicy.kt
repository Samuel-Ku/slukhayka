package com.slukhayka.audiobooks.data.listening

/**
 * ADR-0051 (spec-43 T6) — the server-side mirror of one Edition's Listening
 * State. Only the fields Progress Sync carries: position, chapter,
 * completion, preferred speed — never Library Entries, Metadata Overrides or
 * Tombstones, and never another listener's rows.
 */
data class RemoteListeningState(
    val editionId: String,
    val chapterIndex: Int,
    val positionSeconds: Long,
    val isCompleted: Boolean,
    val preferredSpeed: Float?,
    /** Firestore's SERVER timestamp of the newest write — the ONLY clock that arbitrates. */
    val updatedAtServerMs: Long,
    val revision: ProgressRevision? = null
)

/**
 * ADR-0051 (spec-43 T6) — the pure rules of Progress Sync.
 *
 * Last-write-wins by the server timestamp: a remote mirror applies only when
 * it is STRICTLY newer than the newest server state this device has already
 * seen; pushes always claim the latest state and are throttled so the 5-
 * second position ticks stay off the wire (only pauses/seeks/completions go
 * immediately). Device clocks never arbitrate — they only pace the throttle.
 */
object ProgressSyncPolicy {

    /** The quiet ceiling between automatic pushes while playback runs. */
    const val MIN_PUSH_INTERVAL_MS = 60_000L

    /**
     * True when the cloud holds a state this device has not seen yet — the
     * «почав на телефоні — продовж тут» moment. Equal stamps mean the local
     * view already reflects the server (its own push), so nothing moves.
     */
    fun shouldPull(remote: RemoteListeningState?, syncedAtServerMs: Long?): Boolean {
        if (remote === null) return false
        if (remote.updatedAtServerMs <= 0L) return false
        return syncedAtServerMs == null || remote.updatedAtServerMs > syncedAtServerMs
    }

    /**
     * True when a save point may reach the wire. [immediate] marks the honest
     * moments (pause, completion) that bypass the pacing; periodic ticks wait
     * out [MIN_PUSH_INTERVAL_MS] since the last attempt on that Edition.
     */
    fun shouldPush(nowMs: Long, lastAttemptMs: Long?, immediate: Boolean): Boolean {
        if (immediate) return true
        if (lastAttemptMs == null) return true
        return nowMs - lastAttemptMs >= MIN_PUSH_INTERVAL_MS
    }

    /** Deterministic document key — same shape as `book_reviews` (`${workId}_${uid}`). */
    fun documentId(uid: String, editionId: String): String = "${uid}_${editionId}"
}

/**
 * ADR-0051 (spec-43 T6) — the document codec for the `listening_state` base:
 * bounds mirror the security rules so anything the rules accept decodes, and
 * anything corrupt decodes to null (a miss, never a crash).
 *
 * The `updatedAt` field is written BY THE SERVER (`FieldValue.serverTimestamp`
 * at the transport); the codec reads it back but never fabricates it.
 */
object ProgressSyncCodec {

    internal const val LOCAL_REVISION = "_localExactRevision"

    const val FIELD_EDITION_ID = "editionId"
    const val FIELD_UID = "uid"
    const val FIELD_CHAPTER_INDEX = "chapterIndex"
    const val FIELD_POSITION_SECONDS = "positionSeconds"
    const val FIELD_IS_COMPLETED = "isCompleted"
    const val FIELD_PREFERRED_SPEED = "preferredSpeed"
    const val FIELD_UPDATED_AT = "updatedAt"

    private const val ID_MAX = 300
    private const val POSITION_MAX_SECONDS = 86_400L * 100 // a hundred days of one chapter
    private const val SPEED_MIN = 0.25f
    private const val SPEED_MAX = 4.0f

    /** The payload WITHOUT `updatedAt` — the transport adds the server stamp. */
    fun toDocument(uid: String, state: RemoteListeningState): Map<String, Any> {
        val doc = mutableMapOf<String, Any>(
            FIELD_EDITION_ID to state.editionId,
            FIELD_UID to uid,
            FIELD_CHAPTER_INDEX to state.chapterIndex,
            FIELD_POSITION_SECONDS to state.positionSeconds,
            FIELD_IS_COMPLETED to state.isCompleted
        )
        state.preferredSpeed?.let { doc[FIELD_PREFERRED_SPEED] = it }
        return doc
    }

    fun fromDocument(document: Map<String, Any>?): RemoteListeningState? {
        if (document == null) return null
        val editionId = document[FIELD_EDITION_ID] as? String ?: return null
        if (editionId.isEmpty() || editionId.length > ID_MAX) return null
        val chapterIndex = (document[FIELD_CHAPTER_INDEX] as? Number)?.toInt() ?: return null
        val positionSeconds = (document[FIELD_POSITION_SECONDS] as? Number)?.toLong() ?: return null
        val isCompleted = document[FIELD_IS_COMPLETED] as? Boolean ?: return null
        if (chapterIndex < 0) return null
        if (positionSeconds < 0L || positionSeconds > POSITION_MAX_SECONDS) return null
        val speed = when (val raw = document[FIELD_PREFERRED_SPEED]) {
            null -> null
            is Number -> raw.toFloat().takeIf { it in SPEED_MIN..SPEED_MAX } ?: return null
            else -> return null
        }
        val updatedAt = (document[FIELD_UPDATED_AT] as? Number)?.toLong() ?: return null
        if (updatedAt <= 0L) return null // no server vouch, no ordering
        return RemoteListeningState(
            editionId = editionId,
            chapterIndex = chapterIndex,
            positionSeconds = positionSeconds,
            isCompleted = isCompleted,
            preferredSpeed = speed,
            updatedAtServerMs = updatedAt,
            revision = document[LOCAL_REVISION] as? ProgressRevision
        )
    }
}

/** Local proof of an acknowledged representation. Never transmitted. */
data class ProgressRevision(val seconds: Long, val nanos: Int, val fingerprint: String = "") : Comparable<ProgressRevision> {
    init { require(nanos in 0..999999999) }
    val millis: Long get() = seconds * 1000L + nanos / 1000000
    override fun compareTo(other: ProgressRevision): Int =
        compareValuesBy(this, other, ProgressRevision::seconds, ProgressRevision::nanos)
}

internal fun progressFingerprint(fields: Map<String, Any>): String {
    val canonical = fields.filterKeys { it != ProgressSyncCodec.FIELD_UPDATED_AT && it != ProgressSyncCodec.LOCAL_REVISION }
        .toSortedMap().entries.joinToString("") { (key, value) ->
            val text = if (value is Number) value.toDouble().toString() else value.toString()
            "${key.length}:$key${text.length}:$text"
        }
    return java.security.MessageDigest.getInstance("SHA-256").digest(canonical.toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it) }
}

internal enum class ProgressWriteDecision { REJECT, ACKNOWLEDGE, WRITE }

internal fun conditionalProgressDecision(
    exists: Boolean,
    current: ProgressRevision?,
    expected: ProgressRevision?,
    desiredFingerprint: String,
    allowed: Boolean,
    pendingWrites: Boolean = false
): ProgressWriteDecision {
    if (!allowed || pendingWrites || desiredFingerprint.isBlank()) return ProgressWriteDecision.REJECT
    if (!exists) return if (expected == null) ProgressWriteDecision.WRITE else ProgressWriteDecision.REJECT
    if (current == null || current.fingerprint.isBlank()) return ProgressWriteDecision.REJECT
    if (current.fingerprint == desiredFingerprint) return ProgressWriteDecision.ACKNOWLEDGE
    return if (current == expected) ProgressWriteDecision.WRITE else ProgressWriteDecision.REJECT
}
