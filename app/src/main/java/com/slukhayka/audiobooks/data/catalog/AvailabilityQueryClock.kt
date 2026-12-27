package com.slukhayka.audiobooks.data.catalog

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow

/** Cold local clock: only a collector owns a timer, and changed assertions replace its deadline. */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
internal fun availabilityQueryClock(boundaries: Flow<List<Long>>, nowMillis: () -> Long): Flow<Long> =
    boundaries.flatMapLatest { deadlines ->
        flow {
            var now = nowMillis()
            emit(now)
            for (deadline in deadlines.distinct().sorted()) {
                if (deadline <= now) continue
                // A backwards wall-clock adjustment postpones this boundary rather than expiring it early.
                while (now < deadline) {
                    delay(deadline - now)
                    now = nowMillis()
                }
                emit(now)
            }
        }
    }
