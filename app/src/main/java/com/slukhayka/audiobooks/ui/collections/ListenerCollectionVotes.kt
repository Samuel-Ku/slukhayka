package com.slukhayka.audiobooks.ui.collections

import com.slukhayka.audiobooks.data.collections.CollectionIdentity
import com.slukhayka.audiobooks.data.collections.CuratorIdentity
import com.slukhayka.audiobooks.data.collections.PublicCollectionsGate
import com.slukhayka.audiobooks.data.collections.PublishResult
import com.slukhayka.audiobooks.data.collections.PublishedCollection
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Vote state and ordering live on the UI scope. Only the gate calls leave it. */
internal class ListenerCollectionVotes(
    private val scope: CoroutineScope,
    private val gate: PublicCollectionsGate,
    private val currentUid: () -> String?,
    private val onStored: (bookId: String?) -> Unit,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    private class Failure(val uid: String?, val title: String)
    private val refusals = Channel<Failure>(Channel.BUFFERED)

    /** One app-level collector, even while the listener changes pages. */
    fun failures(uid: String?): Flow<String> = refusals.receiveAsFlow()
        .filter { it.uid == uid && uid == currentUid() }
        .map { it.title }

    private var owner: String? = null
    private val votes = mutableMapOf<String, Vote>()
    // An in-flight write survives a listener switch. A returning listener must
    // queue behind it even though the displayed Vote has been replaced.
    private val pendingWrites = mutableMapOf<Pair<String, String>, Mutex>()

    fun forCollection(uid: String?, collection: PublishedCollection): Vote {
        if (owner != uid) {
            votes.clear()
            owner = uid
        }
        return votes.getOrPut(collection.documentId) {
            Vote(uid, collection.documentId, collection.collectionId, collection.authorId)
        }
    }

    inner class Vote internal constructor(
        private val uid: String?,
        private val documentId: String,
        collectionId: String,
        authorId: String,
    ) {
        private val voterKey = CollectionIdentity.voterKey(uid, collectionId)
        private val writeKey = voterKey to documentId
        private val isOwn = authorId.isNotBlank() && authorId == CuratorIdentity.authorId(uid)
        private val confirmed = MutableStateFlow<Int?>(null)
        val stars = confirmed.asStateFlow()
        private var revision = 0L

        private fun current() = uid == currentUid() && votes[documentId] === this

        suspend fun load() {
            if (!current() || isOwn || voterKey.isEmpty()) return
            // A previous page may still be saving this listener's vote. Wait
            // for that commit, but never hold the write lock during a read.
            pendingWrites[writeKey]?.withLock { }
            if (!current()) return
            val read = ++revision
            val saved = withContext(io) { gate.myVote(voterKey) }
            // This gate also returns null on a failed read. A vote can be
            // replaced but never deleted, so null cannot erase confirmed stars.
            if (saved != null && current() && revision == read) confirmed.value = saved
        }

        /** The title belongs to the tap, even if its page closes before the verdict. */
        fun save(stars: Int, title: String, bookId: String? = null) {
            if (!current() || isOwn) return
            scope.launch {
                val writes = pendingWrites.getOrPut(writeKey) { Mutex() }
                try {
                    writes.withLock {
                        if (!current()) return@withLock
                        val stored = voterKey.isNotEmpty() && withContext(io) {
                            gate.vote(documentId, voterKey, stars) == PublishResult.Published
                        }
                        if (!current()) return@withLock
                        if (stored) {
                            revision++
                            confirmed.value = stars
                            onStored(bookId)
                        } else {
                            refusals.send(Failure(uid, title))
                        }
                    }
                } finally {
                    if (!writes.isLocked) pendingWrites.remove(writeKey, writes)
                }
            }
        }
    }
}
