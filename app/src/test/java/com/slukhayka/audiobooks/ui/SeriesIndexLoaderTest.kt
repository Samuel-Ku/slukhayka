package com.slukhayka.audiobooks.ui

import com.slukhayka.audiobooks.data.catalog.CatalogSeries
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine

@OptIn(ExperimentalCoroutinesApi::class)
class SeriesIndexLoaderTest {
    private val first = listOf(CatalogSeries("Перший цикл", "https://example.com/first", null))
    private val next = listOf(CatalogSeries("Інший цикл", "https://example.com/next", null))

    @Test
    fun `loading and successful empty result are distinct and retries do one read`() = runTest {
        var reads = 0
        val loader = SeriesIndexLoader(backgroundScope, StandardTestDispatcher(testScheduler)) {
            reads++
            emptyList()
        }
        loader.open(SeriesIndexSource.CATALOG)
        assertTrue(loader.state.value.isLoading)
        assertFalse(loader.state.value.isEmpty)
        assertFalse(loader.state.value.failed)
        loader.retry()
        runCurrent()
        assertEquals(1, reads)
        assertTrue(loader.state.value.isEmpty)
        assertTrue(loader.state.value.canRetry)
        loader.retry()
        runCurrent()
        assertEquals(2, reads)
    }

    @Test
    fun `failed retry keeps previous data and another retry can replace it`() = runTest {
        var reads = 0
        val loader = SeriesIndexLoader(backgroundScope, StandardTestDispatcher(testScheduler)) {
            when (++reads) {
                1 -> first
                2 -> error("Room read failed")
                else -> next
            }
        }
        loader.open(SeriesIndexSource.CATALOG)
        runCurrent()
        loader.retry()
        assertEquals(first, loader.state.value.items)
        assertTrue(loader.state.value.isLoading)
        runCurrent()
        assertTrue(loader.state.value.failed)
        assertFalse(loader.state.value.isEmpty)
        assertEquals(first, loader.state.value.items)
        loader.retry()
        runCurrent()
        assertEquals(next, loader.state.value.items)
        assertFalse(loader.state.value.failed)
    }

    @Test
    fun `an existing catalogue refresh keeps loading truthfully and rereads only after completion`() = runTest {
        var reads = 0
        val loader = SeriesIndexLoader(backgroundScope, StandardTestDispatcher(testScheduler)) {
            if (++reads == 1) emptyList() else first
        }
        loader.catalogChanged(loading = true, failed = false)
        loader.open(SeriesIndexSource.CATALOG)
        runCurrent()
        assertTrue(loader.state.value.isLoading)
        assertFalse(loader.state.value.isEmpty)
        assertEquals(1, reads)
        loader.catalogChanged(loading = false, failed = false)
        runCurrent()
        assertEquals(2, reads)
        assertEquals(first, loader.state.value.items)
        assertFalse(loader.state.value.isLoading)
        loader.catalogChanged(loading = false, failed = false)
        runCurrent()
        assertEquals(2, reads)
    }

    @Test
    fun `partial catalogue failure preserves rows and never initiates a network refresh`() = runTest {
        var reads = 0
        val loader = SeriesIndexLoader(backgroundScope, StandardTestDispatcher(testScheduler)) { reads++; first }
        loader.open(SeriesIndexSource.CATALOG)
        runCurrent()
        loader.catalogChanged(loading = false, failed = true)
        assertEquals(first, loader.state.value.items)
        assertTrue(loader.state.value.failed)
        loader.retry()
        runCurrent()
        assertEquals(2, reads)
        assertTrue(loader.state.value.failed)
        assertEquals(first, loader.state.value.items)
        loader.open(SeriesIndexSource.OWNED)
        assertTrue(loader.state.value.items.isEmpty())
        runCurrent()
        assertFalse(loader.state.value.failed)
    }

    @Test
    fun `late reads cannot replace another scope a shelf or a closed route`() = runTest {
        var complete: (List<CatalogSeries>) -> Unit = {}
        val loader = SeriesIndexLoader(backgroundScope, StandardTestDispatcher(testScheduler)) { source ->
            if (source == SeriesIndexSource.CATALOG) suspendCoroutine { complete = it::resume } else next
        }
        loader.open(SeriesIndexSource.CATALOG)
        runCurrent()
        loader.open(SeriesIndexSource.OWNED)
        runCurrent()
        complete(first)
        runCurrent()
        assertEquals(next, loader.state.value.items)
        loader.open(SeriesIndexSource.CATALOG)
        runCurrent()
        loader.showShelf(next)
        complete(first)
        runCurrent()
        assertEquals(next, loader.state.value.items)
        assertFalse(loader.state.value.canRetry)
        loader.open(SeriesIndexSource.CATALOG)
        runCurrent()
        loader.close()
        complete(first)
        runCurrent()
        assertEquals(SeriesIndexState(), loader.state.value)
    }
}
