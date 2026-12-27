package com.slukhayka.audiobooks.data.source

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.asContextElement
import okhttp3.Call

/** HTTP calls owned only by one shared search, including bodies still being read. */
internal class SearchHttpCancellation {
    private val calls = mutableSetOf<Call>()
    private var cancelled = false

    fun contextElement() = current.asContextElement(this)

    fun register(call: Call) {
        val reject = synchronized(calls) {
            if (cancelled) true else { calls.add(call); false }
        }
        if (reject) {
            call.cancel()
            throw CancellationException("Search has no subscribers")
        }
    }

    fun cancel() {
        val pending = synchronized(calls) {
            cancelled = true
            calls.toList().also { calls.clear() }
        }
        pending.forEach { it.cancel() }
    }

    fun complete() = synchronized(calls) { calls.clear() }

    companion object {
        private val current = ThreadLocal<SearchHttpCancellation?>()
        fun registerCurrent(call: Call) { current.get()?.register(call) }
    }
}
