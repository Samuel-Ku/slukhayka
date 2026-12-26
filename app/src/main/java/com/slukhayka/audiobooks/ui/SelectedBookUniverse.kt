package com.slukhayka.audiobooks.ui

import com.slukhayka.audiobooks.data.universe.SeriesUniverseContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal suspend fun loadSelectedBookUniverse(
    publicationLock: Any,
    isCurrent: () -> Boolean,
    contextOfBook: suspend () -> SeriesUniverseContext?,
    resolveForBook: suspend () -> Unit,
    publish: (SeriesUniverseContext?) -> Unit
) {
    val cached = contextOfBook()
    currentCoroutineContext().ensureActive()
    synchronized(publicationLock) {
        if (!isCurrent()) return
        publish(cached)
    }
    resolveForBook()
    val resolved = contextOfBook()
    currentCoroutineContext().ensureActive()
    synchronized(publicationLock) {
        if (isCurrent()) publish(resolved)
    }
}
