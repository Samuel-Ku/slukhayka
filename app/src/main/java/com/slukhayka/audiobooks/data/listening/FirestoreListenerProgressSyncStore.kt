package com.slukhayka.audiobooks.data.listening

import android.content.Context
import com.google.firebase.FirebaseApp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Source
import com.google.firebase.Timestamp
import kotlinx.coroutines.CancellationException

/**
 * ADR-0051 (spec-43 T6) — the Firestore implementation of
 * [ListenerProgressSyncStore] over the `listening_state` collection:
 * `{uid}_{editionId}` documents whose `updatedAt` is written by the SERVER.
 *
 * Thin Android glue (like every Firestore store — no unit tests here); the
 * policy and the document shape are pinned by the JVM fixture tests over the
 * seam. Firebase itself is optional: [create] returns null without config,
 * and Progress Sync then simply does not exist — degrade-never by contract.
 */
class FirestoreListenerProgressSyncStore(private val firestore: FirebaseFirestore) :
    ListenerProgressSyncStore {

    override fun isCurrentSession(uid: String): Boolean = try {
        FirebaseAuth.getInstance(firestore.app).currentUser?.uid == uid
    } catch (_: Exception) {
        false
    }

    override suspend fun fetchDocument(documentId: String): Map<String, Any>? {
        val snapshot = firestore.collection(COLLECTION).document(documentId).get(Source.SERVER).awaitListeningRead() ?: return null
        if (snapshot.metadata.hasPendingWrites()) return null
        val data = snapshot.data ?: return null
        val stamp = data[FIELD_UPDATED_AT] as? Timestamp ?: return null
        val confirmed = confirmedListeningDocument(data, false) ?: return null
        return confirmed + (ProgressSyncCodec.LOCAL_REVISION to ProgressRevision(stamp.seconds, stamp.nanoseconds, progressFingerprint(confirmed)))
    }

    override suspend fun writeConditionalDocument(documentId: String, fields: Map<String, Any>,
        expected: ProgressRevision?, stillAllowed: () -> Boolean): Boolean {
        val uid = fields[ProgressSyncCodec.FIELD_UID] as? String ?: return false
        val editionId = fields[ProgressSyncCodec.FIELD_EDITION_ID] as? String ?: return false
        if (documentId != ProgressSyncPolicy.documentId(uid, editionId)) return false
        val reference = firestore.collection(COLLECTION).document(documentId)
        fun permitted() = stillAllowed() && isCurrentSession(uid)
        if (!permitted()) return false
        return try {
            firestore.runTransaction { transaction ->
                val snapshot = transaction.get(reference)
                val data = snapshot.data
                val stamp = data?.get(FIELD_UPDATED_AT) as? Timestamp
                val current = stamp?.let { ProgressRevision(it.seconds, it.nanoseconds, progressFingerprint(data.orEmpty())) }
                val ownerMatches = !snapshot.exists() ||
                    (data?.get(ProgressSyncCodec.FIELD_UID) == uid && data?.get(ProgressSyncCodec.FIELD_EDITION_ID) == editionId)
                when (conditionalProgressDecision(snapshot.exists(), current, expected,
                    progressFingerprint(fields), permitted() && ownerMatches, snapshot.metadata.hasPendingWrites())) {
                    ProgressWriteDecision.REJECT -> false
                    ProgressWriteDecision.ACKNOWLEDGE -> true
                    ProgressWriteDecision.WRITE -> {
                        transaction.set(reference, fields + (FIELD_UPDATED_AT to FieldValue.serverTimestamp()))
                        true
                    }
                }
            }.awaitListeningRead() == true
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) { false }
    }

    companion object {
        /** ADR-0051 (spec-43 T6) — the Progress Sync collection. */
        private const val COLLECTION = "listening_state"
        private const val FIELD_UPDATED_AT = ProgressSyncCodec.FIELD_UPDATED_AT

        /**
         * The default Firebase app's Firestore, or null when Firebase is not
         * configured (no google-services.json).
         */
        fun create(context: Context): FirestoreListenerProgressSyncStore? {
            val app = FirebaseApp.getApps(context).firstOrNull()
                ?: FirebaseApp.initializeApp(context)
                ?: return null
            return FirestoreListenerProgressSyncStore(FirebaseFirestore.getInstance(app))
        }
    }
}
