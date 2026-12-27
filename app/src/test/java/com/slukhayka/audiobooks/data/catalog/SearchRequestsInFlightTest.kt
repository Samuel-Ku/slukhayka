package com.slukhayka.audiobooks.data.catalog

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchRequestsInFlightTest {
    @Test(timeout = 10_000)
    fun `one cancelled waiter leaves one transport for the remaining caller and retry refetches`() = runBlocking {
        val requests = SearchRequestsInFlight<String, Int>(this)
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var calls = 0
        val fetch: suspend () -> Int = {
            calls++
            started.complete(Unit)
            release.await()
            42
        }
        val first = async(start = CoroutineStart.UNDISPATCHED) { requests.run("same", fetch) }
        started.await()
        val second = async(start = CoroutineStart.UNDISPATCHED) { requests.run("same", fetch) }
        first.cancel()
        first.join()
        assertEquals(1, calls)
        release.complete(Unit)
        assertEquals(42, second.await())
        assertEquals(42, requests.run("same", fetch))
        assertEquals(2, calls)
    }

    @Test(timeout = 10_000)
    fun `last cancelled waiter stops transport and immediate retry starts fresh`() = runBlocking {
        val requests = SearchRequestsInFlight<String, Int>(this)
        val started = CompletableDeferred<Unit>()
        val stopped = CompletableDeferred<Unit>()
        val never = CompletableDeferred<Unit>()
        val first = async(start = CoroutineStart.UNDISPATCHED) {
            requests.run("same") {
                started.complete(Unit)
                try { never.await(); 1 } finally { stopped.complete(Unit) }
            }
        }
        started.await()
        first.cancel()
        first.join()
        assertEquals(2, requests.run("same") { 2 })
        stopped.await()
        assertTrue(first.isCancelled)
    }

    @Test(timeout = 10_000)
    fun `different identities run independently and failures can retry`() = runBlocking {
        val requests = SearchRequestsInFlight<String, Int>(this)
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val first = async(start = CoroutineStart.UNDISPATCHED) {
            requests.run("profile-one") { started.complete(Unit); release.await(); 1 }
        }
        started.await()
        assertEquals(2, requests.run("profile-two") { 2 })
        release.complete(Unit)
        assertEquals(1, first.await())
        // A failed request must be detached before a later retry can join it.
        val independent = SearchRequestsInFlight<String, Int>()
        val failure = runCatching { independent.run("failed") { error("transport") } }
        assertTrue(failure.isFailure)
        assertEquals(3, independent.run("failed") { 3 })
    }
}
