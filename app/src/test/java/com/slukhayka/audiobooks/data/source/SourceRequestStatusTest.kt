package com.slukhayka.audiobooks.data.source

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SourceRequestStatusTest {
    @Test
    fun `a deferred concurrent source does not mark its healthy sibling or later walk incomplete`() = runTest {
        val recorded = CompletableDeferred<Unit>()
        val healthy = async {
            SourceRequestStatus.observe {
                recorded.await()
                SourceRequestStatus.record(GateOutcome.Fetched(""))
            }
        }
        val deferred = async {
            SourceRequestStatus.observe {
                SourceRequestStatus.record(GateOutcome.Deferred(1000L))
                recorded.complete(Unit)
            }
        }
        assertTrue(deferred.await().incomplete)
        assertFalse(healthy.await().incomplete)
        assertFalse(SourceRequestStatus.observe { "" }.incomplete)
    }
}
