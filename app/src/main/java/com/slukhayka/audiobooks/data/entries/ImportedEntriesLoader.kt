package com.slukhayka.audiobooks.data.entries

import com.slukhayka.audiobooks.data.db.TriageRow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** The imported queue keeps a failed read distinct from a successfully empty queue. */
class ImportedEntriesLoader(
    private val onFailure: (Exception) -> Unit = {
        java.util.logging.Logger.getLogger("ImportedEntriesLoader")
            .log(java.util.logging.Level.WARNING, "read failed=${it.javaClass.simpleName}")
    },
    private val pending: suspend () -> List<TriageRow>
) {
    sealed interface State {
        val items: List<TriageRow>

        data object NotLoaded : State {
            override val items: List<TriageRow> = emptyList()
        }
        data class Loading(override val items: List<TriageRow>) : State
        data class Ready(override val items: List<TriageRow>) : State
        data class Failed(override val items: List<TriageRow>, val cause: Exception) : State
    }

    private val lock = Any()
    private var revision = 0L
    private var settled: State = State.NotLoaded
    private val mutableState = MutableStateFlow<State>(State.NotLoaded)
    val state: StateFlow<State> = mutableState.asStateFlow()

    /** Calling again retries; an older response cannot replace the latest request's state. */
    suspend fun refresh() {
        val request = synchronized(lock) {
            revision += 1
            mutableState.value = State.Loading(settled.items)
            revision
        }
        try {
            val items = pending()
            currentCoroutineContext().ensureActive()
            synchronized(lock) {
                if (request == revision) {
                    settled = State.Ready(items)
                    mutableState.value = settled
                }
            }
        } catch (cancelled: CancellationException) {
            synchronized(lock) {
                if (request == revision) mutableState.value = settled
            }
            throw cancelled
        } catch (failure: Exception) {
            val accepted = synchronized(lock) {
                if (request == revision) {
                    settled = State.Failed(settled.items, failure)
                    mutableState.value = settled
                    true
                } else false
            }
            if (accepted) runCatching { onFailure(failure) }
        }
    }
}
