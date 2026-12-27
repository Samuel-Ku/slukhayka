package com.slukhayka.audiobooks.data.listening

import com.google.android.gms.tasks.TaskCompletionSource
import com.google.android.gms.tasks.Tasks
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class FirestoreListeningReadTaskTest {
    @Test
    fun `successful reads return data and failures remain misses`() = runBlocking {
        assertEquals("value", Tasks.forResult("value").awaitListeningRead())
        assertNull(Tasks.forException<String>(IllegalStateException("offline")).awaitListeningRead())
    }

    @Test
    fun `independently cancelled Firebase read cancels waiting coroutine`() = runBlocking {
        val cancelled = Tasks.forCanceled<String>()
        val result = async(start = CoroutineStart.UNDISPATCHED) {
            cancelled.awaitListeningRead()
        }
        try {
            result.await()
            fail("Expected CancellationException")
        } catch (_: CancellationException) {
            assertTrue(result.isCancelled)
        }
    }

    @Test
    fun `late read completion preserves caller cancellation`() = runBlocking {
        val source = TaskCompletionSource<String>()
        val result = async(start = CoroutineStart.UNDISPATCHED) {
            source.task.awaitListeningRead()
        }
        result.cancel()
        source.setResult("late")
        try {
            result.await()
            fail("Expected CancellationException")
        } catch (_: CancellationException) {
            assertTrue(result.isCancelled)
        }
    }
}
