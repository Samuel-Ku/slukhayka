package com.slukhayka.audiobooks.data.entries

import com.slukhayka.audiobooks.data.db.TriageRow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ImportedEntriesLoaderTest {
    private val rows = listOf(TriageRow("book", "A book"))

    @Test
    fun `not loaded loading and successfully empty are distinct`() = runTest {
        val response = CompletableDeferred<List<TriageRow>>()
        val loader = ImportedEntriesLoader { response.await() }
        assertEquals(ImportedEntriesLoader.State.NotLoaded, loader.state.value)
        val request = launch { loader.refresh() }
        runCurrent()
        assertEquals(ImportedEntriesLoader.State.Loading(emptyList()), loader.state.value)
        response.complete(emptyList())
        request.join()
        assertEquals(ImportedEntriesLoader.State.Ready(emptyList()), loader.state.value)
    }

    @Test
    fun `first failure stays an error and retry can produce a real empty queue`() = runTest {
        val failure = IllegalStateException("read failed")
        var fail = true
        val loader = ImportedEntriesLoader {
            if (fail) throw failure
            emptyList()
        }
        loader.refresh()
        val state = loader.state.value as ImportedEntriesLoader.State.Failed
        assertSame(failure, state.cause)
        assertEquals(emptyList<TriageRow>(), state.items)
        fail = false
        loader.refresh()
        assertEquals(ImportedEntriesLoader.State.Ready(emptyList()), loader.state.value)
    }

    @Test
    fun `refresh loading and failure retain the last successful rows then retry replaces them`() = runTest {
        var response = CompletableDeferred(rows)
        val loader = ImportedEntriesLoader { response.await() }
        loader.refresh()
        response = CompletableDeferred()
        val request = launch { loader.refresh() }
        runCurrent()
        assertEquals(ImportedEntriesLoader.State.Loading(rows), loader.state.value)
        response.completeExceptionally(IllegalStateException("storage unavailable"))
        request.join()
        assertEquals(rows, (loader.state.value as ImportedEntriesLoader.State.Failed).items)
        response = CompletableDeferred(emptyList())
        loader.refresh()
        assertEquals(ImportedEntriesLoader.State.Ready(emptyList()), loader.state.value)
    }

    @Test
    fun `older successful response cannot overwrite a newer successful read`() = runTest {
        val old = CompletableDeferred<List<TriageRow>>()
        val latest = CompletableDeferred<List<TriageRow>>()
        var calls = 0
        val loader = ImportedEntriesLoader { if (calls++ == 0) old.await() else latest.await() }
        val first = launch { loader.refresh() }
        runCurrent()
        val second = launch { loader.refresh() }
        runCurrent()
        latest.complete(rows)
        second.join()
        old.complete(emptyList())
        first.join()
        assertEquals(ImportedEntriesLoader.State.Ready(rows), loader.state.value)
    }

    @Test
    fun `older failure cannot overwrite the latest result`() = runTest {
        val old = CompletableDeferred<List<TriageRow>>()
        var calls = 0
        val loader = ImportedEntriesLoader { if (calls++ == 0) old.await() else rows }
        val first = launch { loader.refresh() }
        runCurrent()
        loader.refresh()
        old.completeExceptionally(IllegalArgumentException("old failure"))
        first.join()
        assertEquals(ImportedEntriesLoader.State.Ready(rows), loader.state.value)
    }

    @Test
    fun `cancellation propagates and restores the last successful rows`() = runTest {
        var response = CompletableDeferred(rows)
        val loader = ImportedEntriesLoader { response.await() }
        loader.refresh()
        response = CompletableDeferred()
        var cancellationObserved = false
        val request = launch {
            try {
                loader.refresh()
            } catch (cancelled: CancellationException) {
                cancellationObserved = true
                throw cancelled
            }
        }
        runCurrent()
        request.cancel()
        request.join()
        assertTrue(cancellationObserved)
        assertEquals(ImportedEntriesLoader.State.Ready(rows), loader.state.value)
    }

    @Test
    fun `cancelling an older request leaves a newer request loading`() = runTest {
        val response = CompletableDeferred<List<TriageRow>>()
        val loader = ImportedEntriesLoader { response.await() }
        val first = launch { loader.refresh() }
        runCurrent()
        val second = launch { loader.refresh() }
        runCurrent()
        first.cancel()
        first.join()
        assertEquals(ImportedEntriesLoader.State.Loading(emptyList()), loader.state.value)
        response.complete(rows)
        second.join()
        assertEquals(ImportedEntriesLoader.State.Ready(rows), loader.state.value)
    }

    @Test
    fun `cancelling a first read returns to not loaded rather than empty success or failure`() = runTest {
        val response = CompletableDeferred<List<TriageRow>>()
        val loader = ImportedEntriesLoader { response.await() }
        val request = launch { loader.refresh() }
        runCurrent()
        request.cancel()
        request.join()
        assertEquals(ImportedEntriesLoader.State.NotLoaded, loader.state.value)
    }
    @Test
    fun `a read that swallows cancellation cannot publish its returned rows`() = runTest {
        val response = CompletableDeferred<List<TriageRow>>()
        val loader = ImportedEntriesLoader {
            try {
                response.await()
            } catch (_: CancellationException) {
                rows
            }
        }
        val request = launch { loader.refresh() }
        runCurrent()
        request.cancel()
        request.join()
        assertEquals(ImportedEntriesLoader.State.NotLoaded, loader.state.value)
    }

}
