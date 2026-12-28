package com.slukhayka.audiobooks.data.reviews

import android.content.Context
import com.google.android.gms.tasks.Task
import com.google.firebase.FirebaseApp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.ListenSource
import com.google.firebase.firestore.SnapshotListenOptions
import com.google.firebase.firestore.FieldPath
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Query
import java.util.concurrent.Executor
import kotlin.coroutines.resume
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart

/**
 * Spec-40 #277 — the Firestore implementation of [ListenerReviewsStore]:
 * listener reviews in the `book_reviews` collection, document per
 * `${workId}_${uid}`, queried per Work (`workId ==` ordered by `createdAt`
 * desc — with a plain fallback when the compound query has no composite
 * index yet, since the seam sorts client-side anyway) and batched across
 * Works through `whereIn` chunks of 10.
 *
 * Thin Android glue (like the transport adapters — no unit tests here); the
 * read/write policy and the document shape are pinned by the JVM fixture
 * tests over the seam. Firebase itself is optional: [create] returns null
 * when the app has no configuration (no `google-services.json` keys), so
 * the reviews layer simply does not exist and the book page shows no block.
 */
class FirestoreListenerReviewsStore(private val firestore: FirebaseFirestore) : ListenerReviewsStore {

    internal fun currentListenerId() = FirebaseAuth.getInstance(firestore.app).currentUser?.uid

    /** Never sign in or fetch reviews for ranking. Discard the previous account on every switch. */
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    fun cachedOwnRatings(): Flow<Pair<String?, Map<String, Int>>> = callbackFlow {
        val auth = FirebaseAuth.getInstance(firestore.app)
        val listener = FirebaseAuth.AuthStateListener { trySend(it.currentUser?.uid) }
        auth.addAuthStateListener(listener)
        awaitClose { auth.removeAuthStateListener(listener) }
    }.distinctUntilChanged().flatMapLatest { uid ->
        if (uid == null) flowOf(null to emptyMap<String, Int>())
        else cachedRatingsFor(uid).map { uid to it }.onStart { emit(uid to emptyMap()) }
    }.catch { emit(null to emptyMap()) }.distinctUntilChanged()

    private fun cachedRatingsFor(uid: String): Flow<Map<String, Int>> = callbackFlow {
        val options = SnapshotListenOptions.Builder().setSource(ListenSource.CACHE).build()
        val registration = firestore.collection(COLLECTION).whereEqualTo("uid", uid)
            .addSnapshotListener(options) { snapshot, _ ->
                // Local edits, rollback and deletion all replace the entire snapshot.
                val ratings = snapshot?.documents.orEmpty().mapNotNull { doc ->
                    doc.data?.let { ListenerReviewCodec.ownRating(uid, doc.id, it) }
                }.toMap()
                trySend(ratings)
            }
        awaitClose { registration.remove() }
    }.conflate()

    /** The profile reads only this listener's locally cached ratings. */
    suspend fun cachedRatings(uid: String): List<ListenerReview> {
        if (uid.isBlank()) return emptyList()
        return firestore.collection(COLLECTION).whereEqualTo("uid", uid)
            .get(com.google.firebase.firestore.Source.CACHE)
            .awaitSnapshot()?.documents.orEmpty()
            .filterNot { it.hasPendingWrites }
            .mapNotNull { ListenerReviewCodec.fromMap(it.data) }
            .filter { it.uid == uid }
            .sortedByDescending { it.editedAt ?: it.createdAt }
    }

    override suspend fun queryWorkDocuments(workId: String): List<Map<String, Any>> =
        queryWorkDocumentsOrNull(workId).orEmpty()

    /**
     * Spec-620 (#623) — the read keeps a transport failure apart from a real
     * empty: the ordered query falling back to the plain one is normal (no
     * composite index yet), but a FAILING plain query is null, so the screen
     * can keep its last confirmed snapshot instead of showing an empty
     * community.
     */
    override suspend fun queryWorkDocumentsOrNull(workId: String): List<Map<String, Any>>? =
        queryWorkSnapshot(workId)?.documents
            ?.filterNot { it.hasPendingWrites }
            ?.map { it.data }

    override suspend fun queryWorkSnapshot(workId: String): ReviewQuerySnapshot? {
        val ordered = try {
            firestore.collection(COLLECTION)
                .whereEqualTo(FIELD_WORK_ID, workId)
                .orderBy(FIELD_CREATED_AT, Query.Direction.DESCENDING)
                .get()
                .awaitSnapshot()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
        if (ordered != null) return ordered
        return firestore.collection(COLLECTION)
            .whereEqualTo(FIELD_WORK_ID, workId)
            .get()
            .awaitSnapshot()
    }

    override suspend fun queryWorksDocuments(workIds: List<String>): List<Map<String, Any>> {
        val result = mutableListOf<Map<String, Any>>()
        for (chunk in workIds.chunked(MAX_WHERE_IN)) {
            val snapshot = firestore.collection(COLLECTION)
                .whereIn(FIELD_WORK_ID, chunk)
                .get()
                .awaitSnapshot()
            result += snapshot?.documents.orEmpty()
                .filterNot { it.hasPendingWrites }
                .map { it.data }
        }
        return result
    }

    override suspend fun enqueueDocument(
        documentId: String,
        document: Map<String, Any>
    ): ReviewWriteReceipt {
        // set() synchronously enters Firestore's local persistence queue. Its
        // Task is the later backend acknowledgement and can remain pending for
        // the whole offline period, so never await it on the enqueue path.
        return try {
            firestore.collection(COLLECTION).document(documentId).set(document)
                .toReviewWriteReceipt()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            ReviewWriteReceipt.Rejected
        }
    }

    override suspend fun removeDocument(documentId: String): Boolean = try {
        firestore.collection(COLLECTION).document(documentId).delete()
            .awaitReviewWriteResult()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        false
    }

    /**
     * Spec-620 (#626) — `delete()` synchronously enters Firestore's local
     * persistence queue; its Task is the later backend acknowledgement and may
     * stay pending for the whole offline period. The local acceptance is
     * therefore immediate, and the caller never waits for the network.
     */
    override suspend fun enqueueDelete(documentId: String): ReviewDeleteReceipt = try {
        val acknowledgement = firestore.collection(COLLECTION).document(documentId).delete()
        ReviewDeleteReceipt.Queued { acknowledgement.awaitReviewWriteResult() }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        ReviewDeleteReceipt.Rejected
    }

    /** Read metadata is local transport state, never a field in a shared document. */
    private suspend fun Task<com.google.firebase.firestore.QuerySnapshot>.awaitSnapshot(): ReviewQuerySnapshot? =
        suspendCancellableCoroutine { continuation ->
            addOnSuccessListener(reviewWriteTaskExecutor) { snapshot ->
                if (continuation.isActive) {
                    continuation.resume(
                        ReviewQuerySnapshot(
                            snapshot.documents.mapNotNull { document ->
                                document.data?.let { data ->
                                    ReviewDocumentSnapshot(data, document.metadata.hasPendingWrites())
                                }
                            },
                            if (snapshot.metadata.isFromCache) ReviewReadProvenance.CACHE
                            else ReviewReadProvenance.SERVER,
                        )
                    )
                }
            }
            addOnFailureListener(reviewWriteTaskExecutor) {
                if (continuation.isActive) continuation.resume(null)
            }
            addOnCanceledListener(reviewWriteTaskExecutor) {
                if (continuation.isActive) {
                    continuation.cancel(CancellationException("Firestore review query was cancelled"))
                }
            }
        }

    companion object {
        /** Spec-40 #277 — the listener-reviews collection. */
        private const val COLLECTION = "book_reviews"
        private const val FIELD_WORK_ID = "workId"
        private const val FIELD_CREATED_AT = "createdAt"

        /** Firestore's `whereIn` value bound — the batch chunk size. */
        private const val MAX_WHERE_IN = 10

        /**
         * The default Firebase app's Firestore, or null when Firebase is not
         * configured (no google-services.json — [FirebaseApp.initializeApp]
         * then returns null instead of throwing).
         */
        fun create(context: Context): FirestoreListenerReviewsStore? {
            val app = FirebaseApp.getApps(context).firstOrNull()
                ?: FirebaseApp.initializeApp(context)
                ?: return null
            return FirestoreListenerReviewsStore(FirebaseFirestore.getInstance(app))
        }
    }
}

/** Local enqueue is immediate; callers decide separately when to await the backend. */
internal fun Task<*>.toReviewWriteReceipt(): ReviewWriteReceipt =
    ReviewWriteReceipt.Queued {
        if (awaitReviewWriteResult()) {
            ReviewRemoteResult.PUBLISHED
        } else {
            ReviewRemoteResult.FAILED
        }
    }

/** The write Task's result without turning failure or cancellation into success. */
internal suspend fun Task<*>.awaitReviewWriteResult(): Boolean =
    suspendCancellableCoroutine { continuation ->
        addOnSuccessListener(reviewWriteTaskExecutor) {
            if (continuation.isActive) continuation.resume(true)
        }
        addOnFailureListener(reviewWriteTaskExecutor) {
            if (continuation.isActive) continuation.resume(false)
        }
        addOnCanceledListener(reviewWriteTaskExecutor) {
            if (continuation.isActive) {
                // Firebase cancelled its own Task: that is a remote failure,
                // not cancellation of the caller's coroutine.
                continuation.resume(false)
            }
        }
    }

private val reviewWriteTaskExecutor = Executor { command -> command.run() }
