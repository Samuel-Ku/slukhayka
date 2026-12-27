package com.slukhayka.audiobooks.data.listening

import com.google.android.gms.tasks.Task
import java.util.concurrent.Executor
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine

internal suspend fun <T> Task<T>.awaitListeningRead(): T? =
    suspendCancellableCoroutine { continuation ->
        addOnCompleteListener(Executor { it.run() }) { task ->
            if (!continuation.isActive) return@addOnCompleteListener
            when {
                task.isCanceled -> continuation.cancel()
                task.isSuccessful -> continuation.resume(task.result)
                else -> continuation.resume(null)
            }
        }
    }
