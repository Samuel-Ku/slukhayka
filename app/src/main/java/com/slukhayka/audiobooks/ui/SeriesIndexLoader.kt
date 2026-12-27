package com.slukhayka.audiobooks.ui

import com.slukhayka.audiobooks.data.catalog.CatalogSeries
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.launch

/** Local index reads have a different lifecycle from a catalogue network refresh. */
enum class SeriesIndexSource { OWNED, CATALOG }
enum class SeriesIndexPhase { CLOSED, LOADING, READY, FAILED }

data class SeriesIndexState(
    val items: List<CatalogSeries> = emptyList(),
    val phase: SeriesIndexPhase = SeriesIndexPhase.CLOSED,
    val source: SeriesIndexSource? = null,
    val catalogLoading: Boolean = false,
    val catalogFailed: Boolean = false
) {
    val isLoading: Boolean get() = phase == SeriesIndexPhase.LOADING || catalogLoading
    val failed: Boolean get() = !isLoading && (phase == SeriesIndexPhase.FAILED || catalogFailed)
    val isEmpty: Boolean get() = phase == SeriesIndexPhase.READY && !isLoading && !failed && items.isEmpty()
    val canRetry: Boolean get() = source != null && !isLoading
}

/** Retains the last successful rows and rejects results from closed or replaced routes. */
internal class SeriesIndexLoader(
    private val scope: CoroutineScope,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val read: suspend (SeriesIndexSource) -> List<CatalogSeries>
) {
    private val mutableState = MutableStateFlow(SeriesIndexState())
    val state: StateFlow<SeriesIndexState> = mutableState
    private val generation = AtomicLong(0)
    private var job: Job? = null
    private var catalogLoading = false
    private var catalogFailed = false

    fun open(source: SeriesIndexSource) {
        val previous = state.value.takeIf { it.source == source }?.items.orEmpty()
        val request = generation.incrementAndGet()
        job?.cancel()
        mutableState.value = SeriesIndexState(previous, SeriesIndexPhase.LOADING, source,
            catalogLoading && source == SeriesIndexSource.CATALOG,
            catalogFailed && source == SeriesIndexSource.CATALOG)
        job = scope.launch(dispatcher) {
            try {
                val rows = read(source)
                mutableState.update { current ->
                    if (generation.get() == request) current.copy(items = rows, phase = SeriesIndexPhase.READY) else current
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                mutableState.update { current ->
                    if (generation.get() == request) current.copy(phase = SeriesIndexPhase.FAILED) else current
                }
            }
        }
    }

    fun retry() {
        val current = state.value
        if (current.canRetry) current.source?.let(::open)
    }

    /** Observe an existing refresh; finishing it only re-reads Room, never starts another refresh. */
    fun catalogChanged(loading: Boolean, failed: Boolean) {
        val finished = catalogLoading && !loading
        catalogLoading = loading
        catalogFailed = failed
        if (state.value.source == SeriesIndexSource.CATALOG) {
            mutableState.update { it.copy(catalogLoading = loading, catalogFailed = failed) }
            if (finished) open(SeriesIndexSource.CATALOG)
        }
    }

    fun showShelf(items: List<CatalogSeries>) {
        generation.incrementAndGet()
        job?.cancel()
        mutableState.value = SeriesIndexState(items, SeriesIndexPhase.READY)
    }

    fun close() {
        generation.incrementAndGet()
        job?.cancel()
        job = null
        mutableState.value = SeriesIndexState()
    }
}
