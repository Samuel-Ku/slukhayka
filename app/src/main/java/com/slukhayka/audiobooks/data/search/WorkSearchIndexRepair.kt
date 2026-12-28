package com.slukhayka.audiobooks.data.search

import com.slukhayka.audiobooks.data.db.AudiobookDao
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.yield

const val WORK_SEARCH_PROJECTION_VERSION = 5

/** Rebuild the local projection in bounded transactions, then persist completion. */
suspend fun AudiobookDao.repairWorkSearchIndex(
    storedVersion: Int,
    markComplete: (Int) -> Unit
) {
    if (storedVersion >= WORK_SEARCH_PROJECTION_VERSION) return
    var after = ""
    while (true) {
        currentCoroutineContext().ensureActive()
        val ids = repairWorkSearchPage(after, 100)
        if (ids.isEmpty()) break
        after = ids.last()
        yield()
    }
    currentCoroutineContext().ensureActive()
    markComplete(WORK_SEARCH_PROJECTION_VERSION)
}
