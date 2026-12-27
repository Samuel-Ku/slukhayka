package com.slukhayka.audiobooks.data.source

import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.asContextElement
import kotlinx.coroutines.withContext

/**
 * Status of one adapter walk, including legacy blocking requests. Adapters keep
 * their already parsed cards when a later page is deferred; the owner can still
 * distinguish that partial list from a complete answer. The coroutine element
 * follows dispatcher hops and isolates concurrent sources and refreshes.
 */
internal object SourceRequestStatus {
    private val current = ThreadLocal<AtomicBoolean?>()

    data class Observation<T>(val value: T, val incomplete: Boolean)

    suspend fun <T> observe(block: suspend () -> T): Observation<T> {
        val incomplete = AtomicBoolean(false)
        val value = withContext(current.asContextElement(incomplete)) { block() }
        return Observation(value, incomplete.get())
    }

    fun <T> record(outcome: GateOutcome<T>): GateOutcome<T> {
        if (outcome is GateOutcome.Deferred || outcome == GateOutcome.Unavailable) {
            current.get()?.set(true)
        }
        return outcome
    }
}
