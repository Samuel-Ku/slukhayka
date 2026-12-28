package com.slukhayka.audiobooks.data.listening

import kotlinx.coroutines.CancellationException

interface ListenerProgressSyncStore {
    /** Synchronous check for a session change while Room or a server request was suspended. */
    fun isCurrentSession(uid: String): Boolean

    suspend fun pull(uid: String, editionId: String): RemoteListeningState? = try {
        val document = fetchDocument(ProgressSyncPolicy.documentId(uid, editionId))
        if (document?.get(ProgressSyncCodec.FIELD_UID) != uid) null
        else ProgressSyncCodec.fromDocument(document)?.takeIf { it.editionId == editionId }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) { null }

    suspend fun pushConditional(uid: String, state: RemoteListeningState,
        expected: ProgressRevision?, stillAllowed: () -> Boolean): ProgressRevision? {
        if (!stillAllowed()) return null
        val id = ProgressSyncPolicy.documentId(uid, state.editionId)
        val fields = ProgressSyncCodec.toDocument(uid, state)
        return try {
            if (!writeConditionalDocument(id, fields, expected, stillAllowed) || !stillAllowed()) return null
            val confirmed = fetchDocument(id) ?: return null
            if (!stillAllowed() || progressFingerprint(confirmed) != progressFingerprint(fields)) return null
            (confirmed[ProgressSyncCodec.LOCAL_REVISION] as? ProgressRevision)?.takeIf {
                it.fingerprint == progressFingerprint(fields)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) { null }
    }

    suspend fun fetchDocument(documentId: String): Map<String, Any>?

    /** Must be an online transaction, never a persistent offline write. */
    suspend fun writeConditionalDocument(documentId: String, fields: Map<String, Any>,
        expected: ProgressRevision?, stillAllowed: () -> Boolean): Boolean
}
