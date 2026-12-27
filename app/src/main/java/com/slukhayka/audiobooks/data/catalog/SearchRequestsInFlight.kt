package com.slukhayka.audiobooks.data.catalog

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import com.slukhayka.audiobooks.data.source.SearchHttpCancellation

/** Shares running requests only. The last departing caller cancels the transport. */
internal class SearchRequestsInFlight<K, V>(
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
) {
    private class Request<V>(val result: Deferred<V>, val http: SearchHttpCancellation, var waiters: Int = 0)
    private val requests = mutableMapOf<K, Request<V>>()

    suspend fun run(key: K, fetch: suspend () -> V): V {
        currentCoroutineContext().ensureActive()
        val request = synchronized(requests) {
            val active = requests[key]?.takeUnless { it.result.isCompleted }
            val selected = active ?: run {
                val http = SearchHttpCancellation()
                Request(scope.async(start = CoroutineStart.LAZY) {
                    try { withContext(http.contextElement()) { fetch() } }
                    finally { http.complete() }
                }, http)
            }.also { created ->
                requests[key] = created
                created.result.invokeOnCompletion {
                    synchronized(requests) {
                        if (requests[key] === created) requests.remove(key)
                    }
                }
            }
            selected.waiters++
            selected
        }
        return try {
            request.result.await()
        } finally {
            val cancel = synchronized(requests) {
                request.waiters--
                if (request.waiters == 0) {
                    if (requests[key] === request) requests.remove(key)
                    true
                } else false
            }
            if (cancel) {
                request.result.cancel()
                request.http.cancel()
            }
        }
    }
}
