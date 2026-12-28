package com.slukhayka.audiobooks.ui.collections

import com.slukhayka.audiobooks.data.collections.CollectionIdentity
import com.slukhayka.audiobooks.data.collections.CuratorIdentity
import com.slukhayka.audiobooks.data.collections.InMemorySharedCollections
import com.slukhayka.audiobooks.data.collections.ListenerCollection
import com.slukhayka.audiobooks.data.collections.ListenerCollectionItem
import com.slukhayka.audiobooks.data.collections.ListenerCollectionsSharedStore
import com.slukhayka.audiobooks.data.collections.PublicCollectionsGate
import com.slukhayka.audiobooks.data.collections.PublishResult
import com.slukhayka.audiobooks.data.collections.PublishedCollection
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ListenerCollectionVotesTest {
    private val store = InMemorySharedCollections()
    private var uid: String? = "reader"
    private val refreshed = mutableListOf<String?>()
    private val writes = mutableListOf<Int>()
    private var beforeWrite: suspend (Int) -> Unit = {}
    private var afterRead: suspend (Int?) -> Int? = { it }
    private val delayed = object : ListenerCollectionsSharedStore by store {
        override suspend fun myVote(voterKey: String) = afterRead(store.myVote(voterKey))

        override suspend fun vote(documentId: String, voterKey: String, stars: Int): PublishResult {
            writes.add(stars)
            beforeWrite(stars)
            return store.vote(documentId, voterKey, stars)
        }
    }

    private fun TestScope.module() = ListenerCollectionVotes(
        backgroundScope, PublicCollectionsGate(delayed), { uid }, { refreshed.add(it) },
        StandardTestDispatcher(testScheduler),
    )

    private suspend fun publish(id: String): PublishedCollection {
        val author = CuratorIdentity.authorId("curator")
        store.publish(
            ListenerCollection(id, "Title $id", "", 1L, listOf(ListenerCollectionItem("book-$id", "", 1L))),
            author, "Curator",
        )
        return store.publishedBy(author).single { it.collectionId == id }
    }

    @Test
    fun `a delayed read cannot replace a newer save or another open collection`() = runTest {
        val votes = module()
        val a = publish("A")
        val b = publish("B")
        store.vote(a.documentId, CollectionIdentity.voterKey(uid, "A"), 2)
        store.vote(b.documentId, CollectionIdentity.voterKey(uid, "B"), 3)
        val release = CompletableDeferred<Unit>()
        afterRead = { previous ->
            if (previous == 2) release.await()
            previous
        }
        val first = votes.forCollection(uid, a)
        launch { first.load() }
        runCurrent()
        first.save(5, a.title, "book-A")
        val second = votes.forCollection(uid, b)
        assertNull(second.stars.value)
        second.load()
        runCurrent()
        assertEquals(5, first.stars.value)
        release.complete(Unit)
        runCurrent()
        assertEquals(3, second.stars.value)
        assertEquals(listOf("book-A"), refreshed)
        val reopened = votes.forCollection(uid, a)
        assertEquals(5, reopened.stars.value)
        afterRead = { null } // The Firestore adapter also returns null on read failure.
        reopened.load()
        assertEquals(5, reopened.stars.value)
    }

    @Test
    fun `repeat taps reach storage in order while a different collection can finish first`() = runTest {
        val votes = module()
        val a = publish("A")
        val b = publish("B")
        val release = CompletableDeferred<Unit>()
        beforeWrite = { if (it == 2) release.await() }
        val first = votes.forCollection(uid, a)
        first.save(2, a.title)
        first.save(5, a.title)
        val second = votes.forCollection(uid, b)
        second.save(4, b.title)
        runCurrent()
        assertEquals(listOf(2, 4), writes)
        assertNull(first.stars.value)
        assertEquals(4, second.stars.value)
        release.complete(Unit)
        runCurrent()
        assertEquals(listOf(2, 4, 5), writes)
        assertEquals(5, store.myVote(CollectionIdentity.voterKey(uid, "A")))
        assertEquals(5, first.stars.value)
        assertEquals(4, second.stars.value)
    }

    @Test
    fun `returning listener reads their pending vote even without voting again`() = runTest {
        val votes = module()
        val a = publish("A")
        val key = CollectionIdentity.voterKey(uid, "A")
        store.vote(a.documentId, key, 4)
        val release = CompletableDeferred<Unit>()
        beforeWrite = { release.await() }
        votes.forCollection(uid, a).save(1, a.title)
        runCurrent()

        uid = "other"
        votes.forCollection(uid, a)
        uid = "reader"
        val reopened = votes.forCollection(uid, a)
        launch { reopened.load() }
        runCurrent()
        assertEquals(4, store.myVote(key))

        release.complete(Unit)
        runCurrent()
        assertEquals(1, store.myVote(key))
        assertEquals(1, reopened.stars.value)
    }

    @Test
    fun `returning listener saves after their previous pending vote while another listener can still vote`() = runTest {
        val votes = module()
        val a = publish("A")
        val release = CompletableDeferred<Unit>()
        beforeWrite = { if (it == 1) release.await() }
        votes.forCollection(uid, a).save(1, a.title)
        runCurrent()

        uid = "other"
        votes.forCollection(uid, a).save(3, a.title)
        runCurrent()
        assertEquals(3, store.myVote(CollectionIdentity.voterKey(uid, "A")))

        uid = "reader"
        val reopened = votes.forCollection(uid, a)
        reopened.save(5, a.title)
        runCurrent()
        assertEquals(listOf(1, 3), writes)
        assertNull(reopened.stars.value)

        release.complete(Unit)
        runCurrent()
        assertEquals(listOf(1, 3, 5), writes)
        assertEquals(5, store.myVote(CollectionIdentity.voterKey(uid, "A")))
        assertEquals(5, reopened.stars.value)
    }

    @Test
    fun `offline refusal names the original collection once across navigation and leaves stars alone`() = runTest {
        val votes = module()
        val a = publish("A")
        val b = publish("B")
        val first = votes.forCollection(uid, a)
        first.save(3, a.title)
        runCurrent()
        val release = CompletableDeferred<Unit>()
        beforeWrite = { release.await() }
        first.save(2, a.title)
        runCurrent()
        val second = votes.forCollection(uid, b)
        store.online = false
        release.complete(Unit)
        runCurrent()
        val errors = mutableListOf<String>()
        val observer = backgroundScope.launch { votes.failures(uid).toList(errors) }
        runCurrent()
        observer.cancel()
        backgroundScope.launch { votes.failures(uid).toList(errors) }
        runCurrent()
        assertEquals(listOf(a.title), errors)
        assertEquals(3, first.stars.value)
        assertNull(second.stars.value)
        assertEquals(1, refreshed.size)
    }

    @Test
    fun `switching listeners discards old stars and refusals and blocks author votes`() = runTest {
        val votes = module()
        val a = publish("A")
        val old = votes.forCollection(uid, a)
        val release = CompletableDeferred<Unit>()
        beforeWrite = { release.await() }
        old.save(1, a.title)
        runCurrent()
        uid = "curator"
        val own = votes.forCollection(uid, a)
        own.save(5, a.title)
        old.save(4, a.title)
        store.online = false
        release.complete(Unit)
        val errors = mutableListOf<String>()
        backgroundScope.launch { votes.failures(uid).toList(errors) }
        runCurrent()
        assertTrue(errors.isEmpty())
        assertNull(own.stars.value)
        assertEquals(listOf(1), writes)
        assertTrue(refreshed.isEmpty())
    }

    @Test
    fun `a missing listener gets one named refusal without writing`() = runTest {
        uid = null
        val votes = module()
        val a = publish("A")
        val errors = mutableListOf<String>()
        backgroundScope.launch { votes.failures(uid).toList(errors) }
        votes.forCollection(uid, a).save(4, a.title)
        runCurrent()
        assertEquals(listOf(a.title), errors)
        assertTrue(writes.isEmpty())
    }
}
