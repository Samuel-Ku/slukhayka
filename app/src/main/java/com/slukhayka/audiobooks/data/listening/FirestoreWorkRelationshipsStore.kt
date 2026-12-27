package com.slukhayka.audiobooks.data.listening

import android.content.Context
import com.google.firebase.FirebaseApp
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Source
import kotlinx.coroutines.CancellationException

/**
 * #581 W0.3 — the Firestore implementation of [WorkRelationshipsStore] over
 * the `work_relationships` collection: thin Android glue in the exact shape
 * of [FirestoreListenerProgressSyncStore] (ADR-0051 house pattern) —
 * server-stamped writes, SERVER-source read-back of the ordering stamp,
 * fail-closed around every call. Firebase itself is optional: [create]
 * returns null without config, and Work-relationship sync then simply does
 * not exist — degrade-never by contract.
 */
class FirestoreWorkRelationshipsStore(private val firestore: FirebaseFirestore) :
    WorkRelationshipsStore {

    override suspend fun fetchDocument(documentId: String): Map<String, Any>? =
        firestore.collection(WorkRelationshipsCodec.COLLECTION).document(documentId)
            .get().awaitListeningRead()?.let { confirmedListeningDocument(it.data, it.metadata.hasPendingWrites()) }

    override suspend fun writeDocument(documentId: String, fields: Map<String, Any>): Boolean {
        val stamped = fields + mapOf(WorkRelationshipsCodec.FIELD_UPDATED_AT to FieldValue.serverTimestamp())
        return try {
            firestore.collection(WorkRelationshipsCodec.COLLECTION).document(documentId)
                .set(stamped).awaitListeningWriteCompletion()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            false
        }
    }

    override suspend fun readServerUpdatedAtMs(documentId: String, expectedFields: Map<String, Any>): Long? {
        val snapshot = firestore.collection(WorkRelationshipsCodec.COLLECTION).document(documentId)
            .get(Source.SERVER) // the ordering stamp only counts when the server vouches for it
            .awaitListeningRead()
            ?: return null
        val confirmed = confirmedListeningDocument(snapshot.data, snapshot.metadata.hasPendingWrites())
        return confirmedListeningWriteStamp(confirmed, expectedFields)
    }

    companion object {
        /** The default Firebase app's Firestore, or null when Firebase is not configured. */
        fun create(context: Context): FirestoreWorkRelationshipsStore? {
            val app = FirebaseApp.getApps(context).firstOrNull()
                ?: FirebaseApp.initializeApp(context)
                ?: return null
            return FirestoreWorkRelationshipsStore(FirebaseFirestore.getInstance(app))
        }
    }
}
