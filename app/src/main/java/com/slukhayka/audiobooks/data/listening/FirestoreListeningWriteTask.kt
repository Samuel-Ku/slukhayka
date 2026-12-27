package com.slukhayka.audiobooks.data.listening

import com.google.android.gms.tasks.Task
import java.util.concurrent.Executor
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine

/** Firestore Void writes acknowledge success through task status, not their null result. */
internal suspend fun Task<*>.awaitListeningWriteCompletion(): Boolean =
    suspendCancellableCoroutine { continuation ->
        addOnCompleteListener(Executor { it.run() }) { task ->
            if (!continuation.isActive) return@addOnCompleteListener
            if (task.isCanceled) continuation.cancel()
            else continuation.resume(task.isSuccessful)
        }
    }
