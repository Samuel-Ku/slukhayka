package com.slukhayka.audiobooks.data.listening

import com.google.android.gms.tasks.TaskCompletionSource
import com.google.android.gms.tasks.Tasks
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class FirestoreListeningWriteTaskTest {
    @Test
    fun `successful Void write is acknowledged`() = runBlocking {
        assertTrue(Tasks.forResult<Void>(null).awaitListeningWriteCompletion())
    }

    @Test
    fun `failed write is not acknowledged`() = runBlocking {
        assertFalse(Tasks.forException<Void>(IllegalStateException("rejected"))
            .awaitListeningWriteCompletion())
    }

    @Test
    fun `caller cancellation propagates and late success stays cancelled`() = runBlocking {
        val source = TaskCompletionSource<Void>()
        val result = async(start = CoroutineStart.UNDISPATCHED) {
            source.task.awaitListeningWriteCompletion()
        }
        result.cancel()
        try {
            result.await()
            fail("Expected CancellationException")
        } catch (_: CancellationException) {
            assertTrue(result.isCancelled)
        }
        source.setResult(null)
        assertTrue(result.isCancelled)
    }

    @Test
    fun `cancelled Firebase task propagates cancellation`() = runBlocking {
        val cancelled = Tasks.forCanceled<Void>()
        val result = async(start = CoroutineStart.UNDISPATCHED) {
            cancelled.awaitListeningWriteCompletion()
        }
        try {
            result.await()
            fail("Expected CancellationException")
        } catch (_: CancellationException) {
            assertTrue(result.isCancelled)
        }
    }
}
