package com.slukhayka.audiobooks.data.metadata

import com.google.android.gms.tasks.Tasks
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FirestoreCandidateWriteTest {
    @Test
    fun `only successful Void writes acknowledge the candidate`() = runBlocking {
        assertTrue(Tasks.forResult<Void>(null).awaitCandidateWrite())
        assertFalse(Tasks.forException<Void>(IllegalStateException("rejected")).awaitCandidateWrite())
        assertFalse(Tasks.forCanceled<Void>().awaitCandidateWrite())
    }
}
