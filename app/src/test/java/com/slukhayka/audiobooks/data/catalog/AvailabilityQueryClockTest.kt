package com.slukhayka.audiobooks.data.catalog

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class AvailabilityQueryClockTest {
    @Test fun `refreshes exactly at boundaries and changed assertions replace pending timer`() = runTest {
        val assertions = MutableStateFlow(listOf(1_000L, 2_000L, 1_000L))
        val times = mutableListOf<Long>()
        val job = backgroundScope.launch { availabilityQueryClock(assertions) { testScheduler.currentTime }.collect { times += it } }
        runCurrent()
        advanceTimeBy(999); runCurrent()
        assertEquals(listOf(0L), times)
        advanceTimeBy(1); runCurrent()
        assertEquals(listOf(0L, 1_000L), times)
        assertions.value = listOf(3_000L)
        runCurrent()
        advanceTimeBy(1_000); runCurrent()
        assertEquals(listOf(0L, 1_000L, 1_000L), times)
        advanceTimeBy(1_000); runCurrent()
        assertEquals(3_000L, times.last())
        job.cancel()
    }

    @Test fun `no subscriber reads the clock and cancellation removes active timer`() = runTest {
        var reads = 0
        val clock = availabilityQueryClock(MutableStateFlow(listOf(1_000L))) { reads++; testScheduler.currentTime }
        assertEquals(0, reads)
        val times = mutableListOf<Long>()
        val job = backgroundScope.launch { clock.collect { times += it } }
        runCurrent()
        job.cancel(); runCurrent()
        advanceTimeBy(2_000); runCurrent()
        assertEquals(listOf(0L), times)
        assertEquals(1, reads)
        assertFalse(job.isActive)
    }
    @Test fun `future observation activates then expires and old boundaries cause no polling`() = runTest {
        val times = mutableListOf<Long>()
        val job = backgroundScope.launch {
            availabilityQueryClock(MutableStateFlow(listOf(-1L, 0L, 500L, 1_500L))) {
                testScheduler.currentTime
            }.collect { times += it }
        }
        runCurrent()
        advanceTimeBy(500); runCurrent()
        advanceTimeBy(1_000); runCurrent()
        advanceTimeBy(100_000); runCurrent()
        assertEquals(listOf(0L, 500L, 1_500L), times)
        job.cancel()
    }

}
