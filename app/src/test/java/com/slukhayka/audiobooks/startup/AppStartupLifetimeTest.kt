package com.slukhayka.audiobooks.startup

import androidx.test.core.app.ApplicationProvider
import com.slukhayka.audiobooks.App
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AppStartupLifetimeTest {
    @Test
    fun `a pending startup task cannot resume after its application terminates`() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<App>()
        val started = CompletableDeferred<Unit>()
        val resume = CompletableDeferred<Unit>()
        var ran = false
        val pending = app.launchAfterAppCheck {
            started.complete(Unit)
            resume.await()
            ran = true
        }
        withTimeout(10_000) { started.await() }
        app.onTerminate()
        resume.complete(Unit)
        withTimeout(10_000) { pending.join() }
        assertTrue(pending.isCancelled)
        assertFalse(ran)
    }
}
