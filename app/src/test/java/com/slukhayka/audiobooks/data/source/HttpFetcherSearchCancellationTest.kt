package com.slukhayka.audiobooks.data.source

import com.slukhayka.audiobooks.data.catalog.SearchRequestsInFlight
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import okio.BufferedSource
import okio.Source
import okio.Timeout
import okio.buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class HttpFetcherSearchCancellationTest {
    private class ReadingCall(private val original: Request) : Call {
        val readsStarted = CountDownLatch(1)
        val readsExited = CountDownLatch(1)
        private val release = CountDownLatch(1)
        val executions = AtomicInteger()
        val cancellations = AtomicInteger()
        private val executed = AtomicBoolean()
        private val cancelled = AtomicBoolean()
        override fun request(): Request = original
        override fun execute(): Response {
            executions.incrementAndGet()
            executed.set(true)
            val body = object : ResponseBody() {
                private val bytes = object : Source {
                    override fun read(sink: Buffer, byteCount: Long): Long {
                        readsStarted.countDown()
                        try {
                            if (!release.await(5, TimeUnit.SECONDS)) throw IOException("uncancelled read timed out")
                            throw IOException("cancelled")
                        } finally { readsExited.countDown() }
                    }
                    override fun timeout(): Timeout = Timeout.NONE
                    override fun close() {}
                }.buffer()
                override fun contentType(): MediaType? = null
                override fun contentLength(): Long = -1
                override fun source(): BufferedSource = bytes
            }
            return Response.Builder().request(original).protocol(Protocol.HTTP_1_1)
                .code(200).message("fixture").body(body).build()
        }
        override fun enqueue(responseCallback: Callback) { error("Synchronous transport only") }
        override fun cancel() { cancellations.incrementAndGet(); cancelled.set(true); release.countDown() }
        override fun isExecuted(): Boolean = executed.get()
        override fun isCanceled(): Boolean = cancelled.get()
        override fun timeout(): Timeout = Timeout.NONE
        override fun clone(): Call = ReadingCall(original)
    }

    @Test
    fun `a body read failure after successful headers marks the walk incomplete`() = runBlocking {
        val fetcher = object : HttpFetcher() {
            override fun createTextCall(request: Request): Call = ReadingCall(request).also { it.cancel() }
        }
        val result = SourceRequestStatus.observe { fetcher.getText("https://fixture.example/search") }
        assertEquals("", result.value)
        assertTrue(result.incomplete)
    }

    @Test(timeout = 10_000)
    fun `only last search subscriber cancels HTTP while its response body is blocked`() = runBlocking {
        val created = java.util.concurrent.atomic.AtomicReference<ReadingCall>()
        val callCreated = CountDownLatch(1)
        val fetcher = object : HttpFetcher() {
            override fun createTextCall(request: Request): Call = ReadingCall(request).also {
                created.set(it)
                callCreated.countDown()
            }
        }
        val shared = SearchRequestsInFlight<String, String>()
        val first = async(start = CoroutineStart.UNDISPATCHED) {
            shared.run("same") { fetcher.getText("https://fixture.example/search") }
        }
        assertTrue(callCreated.await(2, TimeUnit.SECONDS))
        val call = created.get()
        assertTrue(call.readsStarted.await(2, TimeUnit.SECONDS))
        val second = async(start = CoroutineStart.UNDISPATCHED) {
            shared.run("same") { error("A second HTTP request must not be started") }
        }
        try {
            first.cancel()
            withTimeout(2_000) { first.join() }
            assertEquals(1, call.executions.get())
            assertEquals(0, call.cancellations.get())
            assertEquals(1L, call.readsExited.count)
            second.cancel()
            withTimeout(2_000) { second.join() }
            assertTrue("cancel must interrupt the blocked body", call.readsExited.await(2, TimeUnit.SECONDS))
            assertEquals(1, call.executions.get())
            assertEquals(1, call.cancellations.get())
        } finally {
            first.cancel()
            second.cancel()
            call.cancel()
        }
    }

    @Test(timeout = 10_000)
    fun `existing executeRequest fixtures remain the transport override`() = runBlocking {
        var attempts = 0
        val fetcher = object : HttpFetcher() {
            override fun createTextCall(request: Request): Call = error("Fixture overrides executeRequest")
            public override fun executeRequest(url: String, extraHeaders: Map<String, String>): Response {
                attempts++
                return Response.Builder().request(Request.Builder().url(url).build())
                    .protocol(Protocol.HTTP_1_1).code(200).message("fixture").body("ok".toResponseBody()).build()
            }
        }
        assertEquals("ok", SearchRequestsInFlight<String, String>().run("one") {
            fetcher.getText("https://fixture.example/search")
        })
        assertEquals(1, attempts)
    }
}
