package com.slukhayka.audiobooks.data.listening

import kotlinx.coroutines.CancellationException

/**
 * ADR-0051 (spec-43 T6) — the Progress Sync store behind a pure JVM seam,
 * shaped exactly like [com.slukhayka.audiobooks.data.reviews.ListenerReviewsStore]'s
 * philosophy: best-effort and silent by contract — a miss, a failure or a
 * corrupt document yields null / false; cancellation propagates. The read/write
 * POLICY lives in the seam's default methods over a minimal document
 * transport, so it is fixture-testable on an in-memory fake; only the
 * transport is Android glue ([FirestoreListenerProgressSyncStore]).
 *
 * Documents live under the deterministic key `${uid}_${editionId}` — one
 * mirror row per listener per Edition — and the FIELD uid is the ownership
 * anchor the security rules check.
 */
interface ListenerProgressSyncStore {

    /**
     * The cloud's Listening State for one Edition of one listener, or null
     * when it does not exist yet / failed / did not decode.
     */
    suspend fun pull(uid: String, editionId: String): RemoteListeningState? {
        return try {
            val document = fetchDocument(ProgressSyncPolicy.documentId(uid, editionId)) ?: return null
            ProgressSyncCodec.fromDocument(document)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Best-effort upload of this device's state. The transport stamps the
     * write with `FieldValue.serverTimestamp()` — the codec never fabricates
     * an ordering clock. Returns the SERVER timestamp of the accepted write
     * when it can be read back (null offline — the persistence queue still
     * delivers it, the ledger just keeps its older mark).
     */
    suspend fun push(uid: String, state: RemoteListeningState): Long? {
        val id = ProgressSyncPolicy.documentId(uid, state.editionId)
        return try {
            val fields = ProgressSyncCodec.toDocument(uid, state)
            if (!writeDocument(id, fields)) return null
            readServerUpdatedAtMs(id, fields)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
    }

    // ---------------------------------------------------------------------
    // Transport — the ONLY part an implementation supplies. May throw; the
    // seam's policy methods fail closed around every call.
    // ---------------------------------------------------------------------

    /** The raw `listening_state` document, or null when absent. */
    suspend fun fetchDocument(documentId: String): Map<String, Any>?

    /** One idempotent server-stamped write (`set`); true when durably queued/committed. */
    suspend fun writeDocument(documentId: String, fields: Map<String, Any>): Boolean

    /** One server read; return its stamp only when its payload still equals [expectedFields]. */
    suspend fun readServerUpdatedAtMs(documentId: String, expectedFields: Map<String, Any>): Long?
}
