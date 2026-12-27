package com.slukhayka.audiobooks.data.source

import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.asContextElement
import kotlinx.coroutines.withContext

/**
 * Status of one adapter walk, including legacy blocking requests. Adapters keep
 * their already parsed cards when a later page is deferred; the owner can still
 * distinguish that partial list from a complete answer. The coroutine element
 * follows dispatcher hops and isolates concurrent sources and refreshes.
 */
internal object SourceRequestStatus {
    private class Status {
        val incomplete = AtomicBoolean(false)
        val successfulRead = AtomicBoolean(false)
        val uncertainFailure = AtomicBoolean(false)
        val httpResponses = AtomicInteger()
        val goneResponses = AtomicInteger()
    }
    private val current = ThreadLocal<Status?>()

    data class Observation<T>(val value: T, val incomplete: Boolean, val entireRequestGone: Boolean = false)

    suspend fun <T> observe(block: suspend () -> T): Observation<T> {
        val status = Status()
        val value = withContext(current.asContextElement(status)) { block() }
        return Observation(value, status.incomplete.get(),
            status.httpResponses.get() == 1 && status.goneResponses.get() == 1 && !status.successfulRead.get() && !status.uncertainFailure.get())
    }

    /** Raw HTTP evidence; a successful earlier root or cache read rules out whole-walk deletion. */
    fun recordHttpStatus(code: Int) {
        val status = current.get() ?: return
        status.httpResponses.incrementAndGet()
        if (code == 404 || code == 410) status.goneResponses.incrementAndGet()
        if (code in 200..299 || code == 304) status.successfulRead.set(true)
    }

    fun <T> record(outcome: GateOutcome<T>): GateOutcome<T> {
        if (outcome is GateOutcome.Deferred || outcome == GateOutcome.Unavailable) {
            current.get()?.incomplete?.set(true)
        }
        val status = current.get()
        if (outcome is GateOutcome.Deferred || (outcome == GateOutcome.Unavailable && status?.httpResponses?.get() == 0)) {
            status?.uncertainFailure?.set(true)
        }
        if (outcome is GateOutcome.Fresh || outcome is GateOutcome.Fetched) {
            current.get()?.successfulRead?.set(true)
        }
        return outcome
    }
}
