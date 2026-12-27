package com.slukhayka.audiobooks.data.listening

import android.content.Context
import com.google.firebase.FirebaseApp
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Source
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

    override suspend fun fetchDocument(documentId: String): Map<String, Any>? =
        firestore.collection(COLLECTION).document(documentId).get().awaitListeningRead()?.let { confirmedListeningDocument(it.data, it.metadata.hasPendingWrites()) }

    override suspend fun writeDocument(documentId: String, fields: Map<String, Any>): Boolean {
        val stamped = fields + mapOf(FIELD_UPDATED_AT to FieldValue.serverTimestamp())
        return try {
            firestore.collection(COLLECTION).document(documentId).set(stamped).awaitListeningWriteCompletion()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            false
        }
    }

    override suspend fun readServerUpdatedAtMs(documentId: String, expectedFields: Map<String, Any>): Long? {
        val snapshot = firestore.collection(COLLECTION).document(documentId)
            .get(Source.SERVER) // the ordering stamp only counts when the server vouches for it
            .awaitListeningRead()
            ?: return null
        val confirmed = confirmedListeningDocument(snapshot.data, snapshot.metadata.hasPendingWrites())
        return confirmedListeningWriteStamp(confirmed, expectedFields)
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
