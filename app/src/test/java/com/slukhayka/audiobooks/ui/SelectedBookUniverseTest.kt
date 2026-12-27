package com.slukhayka.audiobooks.ui

import com.slukhayka.audiobooks.data.universe.SeriesUniverseContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import org.junit.Test

class SelectedBookUniverseTest {
    private val a = SeriesUniverseContext("A", "Series A", 1, 2)
    private val b = SeriesUniverseContext("B", "Series B", 2, 3)

    @Test
    fun `selection cannot interleave between the current check and publication`() = runTest {
        val lock = Any()
        val checked = CountDownLatch(1)
        val selecting = CountDownLatch(1)
        val selectionFinished = CountDownLatch(1)
        val visible = AtomicReference<SeriesUniverseContext?>()
        var current = true
        val nextSelection = thread {
            check(checked.await(5, TimeUnit.SECONDS))
            selecting.countDown()
            synchronized(lock) {
                current = false
                visible.set(b)
            }
            selectionFinished.countDown()
        }
        try {
            loadSelectedBookUniverse(
                publicationLock = lock,
                isCurrent = {
                    assertTrue(Thread.holdsLock(lock))
                    val result = current
                    checked.countDown()
                    assertTrue(selecting.await(5, TimeUnit.SECONDS))
                    result
                },
                contextOfBook = { a },
                resolveForBook = {},
                publish = {
                    assertTrue(Thread.holdsLock(lock))
                    visible.set(it)
                }
            )
            assertTrue(selectionFinished.await(5, TimeUnit.SECONDS))
            assertEquals(b, visible.get())
        } finally {
            checked.countDown()
            nextSelection.join(5_000)
        }
    }

    @Test
    fun `late cached context cannot replace the next book`() = runTest {
        val cached = CompletableDeferred<SeriesUniverseContext?>()
        var current = true
        var visible: SeriesUniverseContext? = null
        val request = launch {
            loadSelectedBookUniverse(
                publicationLock = Any(),
                isCurrent = { current },
                contextOfBook = { cached.await() },
                resolveForBook = {},
                publish = { visible = it }
            )
        }
        runCurrent()
        current = false
        visible = b
        cached.complete(a)
        request.join()
        assertEquals(b, visible)
    }

    @Test
    fun `late resolved context cannot replace the next book`() = runTest {
        assertLateResolvedIgnored(a)
    }

    @Test
    fun `late resolved null cannot erase the next book`() = runTest {
        assertLateResolvedIgnored(null)
    }

    private suspend fun assertLateResolvedIgnored(result: SeriesUniverseContext?) {
        val resolveStarted = CompletableDeferred<Unit>()
        val finishResolve = CompletableDeferred<Unit>()
        var current = true
        var resolved = false
        var visible: SeriesUniverseContext? = null
        kotlinx.coroutines.coroutineScope {
            val request = launch {
                loadSelectedBookUniverse(
                    publicationLock = Any(),
                    isCurrent = { current },
                    contextOfBook = { if (resolved) result else a },
                    resolveForBook = {
                        resolveStarted.complete(Unit)
                        finishResolve.await()
                        resolved = true
                    },
                    publish = { visible = it }
                )
            }
            resolveStarted.await()
            assertEquals(a, visible)
            current = false
            visible = b
            finishResolve.complete(Unit)
            request.join()
            assertEquals(b, visible)
        }
    }

    @Test
    fun `returning to the same book does not revive its earlier request`() = runTest {
        val firstResolve = CompletableDeferred<Unit>()
        val firstStarted = CompletableDeferred<Unit>()
        var generation = 1L
        var selected = "A"
        var visible: SeriesUniverseContext? = null
        val requestGeneration = generation
        val first = launch {
            loadSelectedBookUniverse(
                publicationLock = Any(),
                isCurrent = { selected == "A" && generation == requestGeneration },
                contextOfBook = { a },
                resolveForBook = {
                    firstStarted.complete(Unit)
                    firstResolve.await()
                },
                publish = { visible = it }
            )
        }
        firstStarted.await()
        selected = "B"
        generation++
        visible = b
        selected = "A"
        generation++
        val refreshed = a.copy(position = 2)
        loadSelectedBookUniverse(
            publicationLock = Any(),
            isCurrent = { selected == "A" && generation == 3L },
            contextOfBook = { refreshed },
            resolveForBook = {},
            publish = { visible = it }
        )
        firstResolve.complete(Unit)
        first.join()
        assertEquals(refreshed, visible)
    }

    @Test
    fun `current book publishes its cached and resolved contexts`() = runTest {
        var resolved = false
        val visible = mutableListOf<SeriesUniverseContext?>()
        loadSelectedBookUniverse(
            publicationLock = Any(),
            isCurrent = { true },
            contextOfBook = { if (resolved) a else null },
            resolveForBook = { resolved = true },
            publish = { visible += it }
        )
        assertEquals(listOf(null, a), visible)
    }

    @Test
    fun `resolve cancellation reaches the caller without another publication`() = runTest {
        val cancellation = CancellationException("cancelled")
        val visible = mutableListOf<SeriesUniverseContext?>()
        var caught: CancellationException? = null
        try {
            loadSelectedBookUniverse(
                publicationLock = Any(),
                isCurrent = { true },
                contextOfBook = { a },
                resolveForBook = { throw cancellation },
                publish = { visible += it }
            )
        } catch (e: CancellationException) {
            caught = e
        }
        assertTrue(caught === cancellation)
        assertEquals(listOf(a), visible)
    }
}
