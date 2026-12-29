package com.slukhayka.audiobooks.data.source

import android.util.Log
import com.slukhayka.audiobooks.data.privacy.AudioNoticePolicy
import com.slukhayka.audiobooks.data.privacy.BlockedAudioNoticeException
import com.slukhayka.audiobooks.data.privacy.BrowserIdentity
import com.slukhayka.audiobooks.data.privacy.TransportClients
import com.slukhayka.audiobooks.data.privacy.TransportPrivacy
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.ensureActive
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody
import java.io.FilterInputStream
import java.io.InputStream
import java.net.URI

/**
 * Minimal JVM HTTP GET used by [SourceAdapter]s. Configurable [referer] so the
 * audiobookmp3 playlist CDN (which 403s without one) can be fetched, and
 * per-request [extraHeaders] for endpoints gated on headers like
 * `X-Requested-With` (sluhay.com.ua — verified in the spec-11 T1 spike).
 * Returns an empty string on any failure — adapters degrade to no results,
 * never throw.
 *
 * Spec-38 (#252): every request looks like ordinary mobile browsing — the UA
 * is the device's real system WebView one ([BrowserIdentity], cached once per
 * process; static fallback in JVM), standard Accept/Accept-Language travel by
 * default, and when the listener chose a privacy route the connection opens
 * through it ([TransportPrivacy]) — wire-level proxy, or URL rewrite for the
 * relay prototype. A chosen route that cannot connect fails the request —
 * there is NO silent fallback to a direct connection.
 *
 * Spec-38 T4 (#256): the engine is the shared OkHttp client
 * ([TransportClients.okHttp]) — one pool, one identity, one route trampoline,
 * and domain names resolved through the DoH door ([TransportDns], encrypted
 * by default with a transparent system-resolver fallback); HttpURLConnection
 * has no seam for a custom resolver, and audit PERF-013 already pointed here.
 * The observable contract is unchanged: same budgets (12 s connect / 18 s
 * read), same headers and override order, redirects followed, `status to
 * body` semantics, streams that disconnect-on-close. Per-source [referer]
 * rules (spec-13) are unaffected. Explicit [userAgent] overrides exist only
 * for tests; production callers leave it null.
 *
 * ADR-0039 / spec #681 T2 (#683): the optional [sourceGate] routes text
 * requests through the ONE politeness gate ([fetchText]); streams
 * ([getStream], [getRangeStream]) never pass it.
 */
open class HttpFetcher(
    private val userAgent: String? = null,
    private val referer: String? = null,
    /**
     * #527 — the hosts (exact or subdomain) the site [referer] may travel to.
     * An EMPTY set keeps the legacy "any host" behaviour for an adapter that
     * never leaves its own domain; an adapter that talks to a media CDN names
     * its hosts here, so the site's Referer can never leak to an unrelated
     * third party (spec-13 per-source referer rule).
     */
    private val refererHosts: Set<String> = emptySet(),
    private val sourceGate: SourceRequestGate? = null,
    /** Class used by the plain [getText] door; explicit calls override it. */
    private val defaultRequestClass: SourceRequestClass = SourceRequestClass.BACKGROUND,
    /** Gate-cache TTL of the plain [getText] door; 0 = current truth. */
    private val defaultCacheTtlMillis: Long = 0L
) {

    /** Open so adapter fixture tests can serve canned content without network. */
    open fun getText(url: String): String = getText(url, emptyMap())

    /**
     * Like [getText] with additional request headers (e.g. the sluhayua
     * `X-Requested-With: XMLHttpRequest` gate). Open so fixture fakes can serve
     * canned content by URL, ignoring headers.
     *
     * ADR-0039 / spec #681 T3 (#684): with a gate installed this door crosses
     * the ONE [SourceRequestGate] with the fetcher's default class; streams,
     * HEAD probes and non-Source hosts stay raw.
     */
    open fun getText(url: String, extraHeaders: Map<String, String>): String =
        getText(url, extraHeaders, defaultRequestClass, defaultCacheTtlMillis)

    /**
     * The explicit-intent variant: the caller names the request class and the
     * cache TTL (0 = current truth). Blocking because [getText] is the legacy
     * transport door; the wait semantics live in the gate's injected sleeper.
     * A deferral or failure degrades to an empty body, never a crash.
     */
    open fun getText(
        url: String,
        extraHeaders: Map<String, String>,
        requestClass: SourceRequestClass,
        cacheTtlMillis: Long
    ): String {
        val gate = effectiveGate(url, extraHeaders) ?: run {
            val (status, body) = getTextResult(url, extraHeaders)
            if (status != HTTP_OK) SourceRequestStatus.record(GateOutcome.Unavailable)
            return body
        }
        val outcome = runBlocking {
            // The blocking door never waits: a dry bucket defers immediately
            // and the jitter gap is skipped, so taps and global search stay
            // responsive (the 2026-09-10 device regression).
            gate.run(url, requestClass, cacheTtlMillis, canWait = false) {
                executeText(url, extraHeaders)
            }
        }
        return when (val observed = SourceRequestStatus.record(outcome)) {
            is GateOutcome.Fresh -> observed.value
            is GateOutcome.Fetched -> observed.value
            is GateOutcome.Deferred, GateOutcome.Unavailable -> ""
        }
    }

    /**
     * The HTTP status + body of one GET — the status-aware variant of
     * [getText] (spec-26 T3: the Wikidata 429 retry needs the status code).
     * The body is "" on any non-200 status or failure; the status is 0 when
     * the request itself failed before a response code existed. Open so
     * fixture fakes can serve canned status+content by URL.
     */
    open fun getTextResult(url: String): Pair<Int, String> = getTextResult(url, emptyMap())

    /** Like [getTextResult] with additional request headers. */
    open fun getTextResult(url: String, extraHeaders: Map<String, String>): Pair<Int, String> {
        val response = executeRequest(url, extraHeaders)
        SourceRequestStatus.recordHttpStatus(response?.code ?: 0)
        if (response == null) return 0 to ""
        return response.use {
            if (it.code == HTTP_OK) it.code to it.body.stringOrEmpty() else it.code to ""
        }
    }

    /**
     * #526 — one CONDITIONAL GET: the caller's stored validator travels as
     * `If-None-Match`/`If-Modified-Since`, and the response's own validator
     * headers come back. A 304 carries no body by design — [ConditionalText.status]
     * is what the caller decides on. Open so fixture fakes can drive it.
     */
    data class ConditionalText(
        val status: Int,
        val body: String,
        val etag: String?,
        val lastModified: String?
    )

    open fun getTextConditional(
        url: String,
        extraHeaders: Map<String, String>,
        etag: String?,
        lastModified: String?
    ): ConditionalText {
        val headers = buildMap {
            putAll(extraHeaders)
            etag?.takeIf { it.isNotBlank() }?.let { put("If-None-Match", it) }
            lastModified?.takeIf { it.isNotBlank() }?.let { put("If-Modified-Since", it) }
        }
        val response = executeRequest(url, headers)
        SourceRequestStatus.recordHttpStatus(response?.code ?: 0)
        if (response == null) return ConditionalText(0, "", etag, lastModified)
        return response.use {
            ConditionalText(
                status = it.code,
                body = if (it.code == HTTP_OK) it.body.stringOrEmpty() else "",
                etag = it.header("ETag") ?: etag,
                lastModified = it.header("Last-Modified") ?: lastModified
            )
        }
    }

    /**
     * ADR-0039 / spec #681 T2 (#683) — the gated text door: the ONE place an
     * HTML/API request to a Source domain crosses the [SourceRequestGate]
     * (fresh cache -> class-aware token -> single-flight -> one-in-flight
     * throat with jitter). Without a configured gate it degrades to the raw
     * transport; failures and deferrals are honest [GateOutcome]s, never
     * exceptions. Streams stay on [getStream] and never pass the gate.
     */
    suspend fun fetchText(
        url: String,
        requestClass: SourceRequestClass,
        cacheTtlMillis: Long = 0L,
        extraHeaders: Map<String, String> = emptyMap()
    ): GateOutcome<String> {
        val gate = effectiveGate(url, extraHeaders)
        val outcome = if (gate == null) rawTextOutcome(url, extraHeaders)
            else gate.run(url, requestClass, cacheTtlMillis) { executeText(url, extraHeaders) }
        return SourceRequestStatus.record(outcome)
    }

    /**
     * A listener-requested multi-page playlist can exceed one token bucket.
     * Wait only for budget deferrals, never retry a failed HTTP request. The
     * caller must bound the complete operation; cancellation interrupts waits.
     * The short cache lets an interrupted resolution reuse completed pages.
     * Pacing stays here at the shared transport, not inside source adapters.
     */
    open suspend fun awaitListenerText(url: String, cacheTtlMillis: Long = 5 * 60_000L): String =
        awaitListenerText(url, cacheTtlMillis, emptyMap())

    /**
     * #1037 — the same wait, with request headers.
     *
     * One SluhayUA import costs the page fetch PLUS one `/play` call per
     * chapter, and a 5-chapter book spends the bucket's whole capacity of six.
     * So the next book's very first request meets an empty bucket; a plain
     * [getText] turns that refusal into "" (measured on device: 1 ms, no
     * network call), the parser reads "no chapters", and the import returns
     * null with nothing to show for it.
     *
     * Waiting is what [awaitListenerText] already exists for; the header
     * variant simply lets the SluhayUA door use it too.
     */
    open suspend fun awaitListenerText(
        url: String,
        cacheTtlMillis: Long,
        extraHeaders: Map<String, String>
    ): String {
        while (true) {
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            when (val result = fetchText(url, SourceRequestClass.LISTENER_ACTION, cacheTtlMillis, extraHeaders)) {
                is GateOutcome.Fresh -> return result.value
                is GateOutcome.Fetched -> return result.value
                is GateOutcome.Deferred -> kotlinx.coroutines.delay(result.retryAfterMs.coerceAtLeast(1L))
                GateOutcome.Unavailable -> return ""
            }
        }
    }

    /**
     * The gate guards clean HTML/API requests to registered Source hosts only.
     * ADR-0039 §8 — a cookie-bearing request IS the live Source session: it
     * spends no tokens and stands in no throat, and its knowledge stays local.
     * Enrichment/update hosts and a process with no gate stay raw too.
     */
    private fun effectiveGate(url: String, extraHeaders: Map<String, String>): SourceRequestGate? {
        if (extraHeaders.any { (name, value) ->
                name.equals("Cookie", ignoreCase = true) && value.isNotBlank()
            }
        ) {
            return null
        }
        val gate = sourceGate ?: SourceGateProvider.current ?: return null
        val host = try {
            URI(url).host?.lowercase()
        } catch (_: Exception) {
            null
        } ?: return null
        return gate.takeIf { SourceRegistry.isSourceHost(host) }
    }

    private fun executeText(url: String, extraHeaders: Map<String, String>): String? {
        val response = executeRequest(url, extraHeaders)
        SourceRequestStatus.recordHttpStatus(response?.code ?: 0)
        if (response == null) return null
        return response.use {
            if (it.code == HTTP_OK) it.body.stringOrEmpty().ifEmpty { null } else null
        }
    }

    private fun rawTextOutcome(url: String, extraHeaders: Map<String, String>): GateOutcome<String> {
        val body = executeText(url, extraHeaders)
        return if (body == null) GateOutcome.Unavailable else GateOutcome.Fetched(body)
    }

    /**
     * #1487 (slice 2) — a bounded TEXT request: the body is read with a hard
     * byte cap BEFORE the caller parses it, and the charset comes from
     * Content-Type exactly as [getText] does. Null on any failure or when the
     * body would exceed [maxBytes]; never throws.
     */
    open fun getTextBounded(
        url: String,
        maxBytes: Int,
        extraHeaders: Map<String, String> = emptyMap()
    ): String? {
        val response = executeRequest(url, extraHeaders) ?: return null
        return response.use { resp ->
            if (resp.code != HTTP_OK) return null
            val body = resp.body ?: return null
            val stream = runCatching { body.byteStream() }.getOrNull() ?: return null
            val charset = resp.header("Content-Type")
                ?.substringAfter("charset=", "")
                ?.substringBefore(';')
                ?.trim()
                ?.trim('"')
                ?.takeIf { it.isNotBlank() }
                ?.let { name -> runCatching { java.nio.charset.Charset.forName(name) }.getOrNull() }
                ?: Charsets.UTF_8
            com.slukhayka.audiobooks.data.source.BoundedBodyReader.read(stream, charset, maxBytes)
        }
    }

    /**
     * #392 — lightweight HEAD for size estimation. Returns Content-Length
     * without fetching the body. Null when the header is missing or the
     * request fails. Never throws. Uses the same privacy route, UA and
     * headers as every other GET.
     */
    open fun headContentLength(url: String, extraHeaders: Map<String, String> = emptyMap()): Long? {
        val request = buildRequest(url, extraHeaders).newBuilder().head().build()
        return try {
            TransportClients.okHttp.newCall(request).execute().use { response ->
                if (response.isSuccessful) {
                    response.header("Content-Length")
                        ?.substringBefore(';')?.trim()?.toLongOrNull()
                        ?.takeIf { it >= 0 }
                } else null
            }
        } catch (e: Exception) {
            val viaPrivacyRoute = TransportPrivacy.currentJavaProxy() != null ||
                TransportPrivacy.isRelayActive()
            Log.w(
                "HttpFetcher",
                "HEAD $url failed" +
                    if (viaPrivacyRoute) " (privacy route active — no direct fallback)" else "",
                e
            )
            null
        }
    }

    /**
     * #516 — availability probe: a lightweight HEAD through the SAME shared
     * stack (app DNS / DoH / privacy route / per-source headers). True on
     * any 2xx/3xx status; false on any failure or refusal — never throws.
     * Open so fixture fakes can decide without network.
     */
    open fun isReachable(url: String, extraHeaders: Map<String, String> = emptyMap()): Boolean {
        // A cleartext URL can never pass the platform's network security policy
        // (UnknownServiceException). Probing it only burns the socket budget and
        // spams the log with a stack trace per seed candidate — skip it honestly.
        if (url.startsWith("http://", ignoreCase = true)) {
            Log.d("HttpFetcher", "reachability probe skipped for cleartext URL: $url")
            return false
        }
        val request = buildRequest(url, extraHeaders).newBuilder().head().build()
        return try {
            TransportClients.okHttp.newCall(request).execute().use { response ->
                response.isSuccessful || response.code in 300..399
            }
        } catch (e: Exception) {
            val viaPrivacyRoute = TransportPrivacy.currentJavaProxy() != null ||
                TransportPrivacy.isRelayActive()
            Log.w(
                "HttpFetcher",
                "HEAD $url failed" +
                    if (viaPrivacyRoute) " (privacy route active — no direct fallback)" else "",
                e
            )
            false
        }
    }

    /**
     * Spec-37 T1 — sized binary GET: the download path's verified transport.
     * Like [getStream] but the response's `Content-Length` travels alongside the
     * stream so the caller can honestly reject a short body. Null when the
     * server omits the header (the caller then falls back to the existing
     * minimal-size threshold). Never throws. Open so fixture fakes can serve
     * in-memory bytes with a canned length.
     */
    data class SizedStream(val stream: InputStream, val contentLength: Long?, val etag: String? = null)

    /** Status-preserving counterpart of [getSizedStream] for recovery policy. */
    data class SizedStreamResult(val status: Int, val sizedStream: SizedStream?)

    open fun getSizedStream(url: String, extraHeaders: Map<String, String> = emptyMap()): SizedStream? {
        return getSizedStreamResult(url, extraHeaders).sizedStream
    }

    /**
     * Keeps a 403/404 distinct from transport failures. Offline recovery may
     * ask for a browser only when the source explicitly refused the stream.
     */
    open fun getSizedStreamResult(
        url: String,
        extraHeaders: Map<String, String> = emptyMap()
    ): SizedStreamResult {
        val response = executeAudioRequest(url, extraHeaders) ?: return SizedStreamResult(0, null)
        return try {
            if (response.code == HTTP_OK) {
                val length = response.header("Content-Length")
                    ?.substringBefore(';')?.trim()?.toLongOrNull()
                    ?.takeIf { it >= 0 }
                SizedStreamResult(HTTP_OK, SizedStream(ownedStream(response), length, response.header("ETag")))
            } else {
                val status = response.code
                response.close()
                SizedStreamResult(status, null)
            }
        } catch (e: Exception) {
            response.close()
            SizedStreamResult(0, null)
        }
    }

    /**
     * ADR-0006 — binary GET: the ONE transport the offline download path
     * uses. Returns null on any failure — the same degrade-never-throw
     * convention as [getText]. The caller owns reading and must close the
     * stream: closing it closes the underlying response (the returned stream
     * owns the response; the pooled connection is released with it). Never
     * throws. Open so fixture fakes can serve in-memory bytes.
     */
    open fun getStream(url: String, extraHeaders: Map<String, String> = emptyMap()): InputStream? {
        val response = executeAudioRequest(url, extraHeaders) ?: return null
        return try {
            if (response.code == HTTP_OK) ownedStream(response)
            else {
                response.close()
                null
            }
        } catch (e: Exception) {
            response.close()
            null
        }
    }

    /** Keep cancellation attached until the last byte, including a stalled response body. */
    internal suspend fun conditionalUtf8(url: String, maxBytes: Int, validator: String?): String? {
        val headers = if (validator == null) emptyMap() else mapOf("If-None-Match" to validator)
        val call = TransportClients.calls.newCall(buildRequest(url, headers))
        return readConditionalText(call, maxBytes)
    }

    /**
     * The single place a request takes shape: the URL goes through the relay
     * seam first (spec-38 T6 — untouched unless the relay route is resolved),
     * then the browser identity headers, the per-source Referer, and finally
     * the caller's own headers (so they can override defaults). Route, DNS
     * and timeouts live on the shared client.
     */
    private fun buildRequest(url: String, extraHeaders: Map<String, String>): Request {
        val parsed = url.toHttpUrlOrNull()
        val secureUrl = parsed?.let { com.slukhayka.audiobooks.data.privacy.KnownSourceHttps.upgrade(it).toString() } ?: url
        val target = TransportPrivacy.rewriteThroughRelay(secureUrl)
        return Request.Builder()
            .url(target)
            .get()
            .header("User-Agent", userAgent ?: BrowserIdentity.currentUserAgent())
            .header("Accept", BrowserIdentity.ACCEPT_HEADER)
            .header("Accept-Language", BrowserIdentity.ACCEPT_LANGUAGE_HEADER)
            .apply { if (referer != null && refererAllowedFor(url, refererHosts)) header("Referer", referer!!) }
            .apply { extraHeaders.forEach { (name, value) -> header(name, value) } }
            .build()
    }

    /**
     * ADR-0024 (#361/#362) — ranged binary GET for the Playback Proxy: the
     * receiver seeks by issuing HTTP Range requests, and the proxy forwards
     * them upstream through this ONE transport (per-source Referer, privacy
     * route, DoH — the same [buildRequest] as every other call). Unlike
     * [getStream]/[getSizedStream] it accepts BOTH 200 (full body, no range
     * honoured) and 206 (partial content) — the status travels with the
     * stream so the proxy can mirror 206 semantics honestly. Returns null on
     * any failure; caller owns reading and closing.
     */
    open fun getRangeStream(url: String, extraHeaders: Map<String, String> = emptyMap()): RangeResponse? {
        val response = executeAudioRequest(url, extraHeaders) ?: return null
        return try {
            if (response.code == HTTP_OK || response.code == HTTP_PARTIAL) {
                RangeResponse(
                    stream = ownedStream(response),
                    status = response.code,
                    contentLength = response.body?.contentLength()?.takeIf { it >= 0 },
                    contentRange = response.header("Content-Range"),
                    contentType = response.header("Content-Type"),
                    etag = response.header("ETag")
                )
            } else {
                response.close()
                null
            }
        } catch (e: Exception) {
            runCatching { response.close() }
            null
        }
    }

    /**
     * One network attempt; any failure degrades to null (never throws).
     * Protected and open so the T2 seam test serves canned responses without
     * network; production never overrides it.
     */
    protected open fun executeRequest(url: String, extraHeaders: Map<String, String>): Response? =
        attemptRequest(url, extraHeaders, audio = false)

    protected open fun executeAudioRequest(url: String, extraHeaders: Map<String, String>): Response? =
        attemptRequest(url, extraHeaders, audio = true)

    /** Call factory seam keeps executeRequest fixture overrides intact. */
    protected open fun createTextCall(request: Request): okhttp3.Call = TransportClients.calls.newCall(request)

    private fun attemptRequest(url: String, extraHeaders: Map<String, String>, audio: Boolean): Response? = try {
        // Check the original locator before a privacy relay rewrites its host.
        if (audio && url.toHttpUrlOrNull()?.let(AudioNoticePolicy::isBlockedAudio) == true) {
            throw BlockedAudioNoticeException()
        }
        val request = buildRequest(url, extraHeaders)
        val call = if (audio) TransportClients.audioCalls.newCall(request) else createTextCall(request)
        if (!audio) SearchHttpCancellation.registerCurrent(call)
        call.execute()
    } catch (cancelled: kotlinx.coroutines.CancellationException) {
        throw cancelled
    } catch (e: Exception) {
        val viaPrivacyRoute = TransportPrivacy.currentJavaProxy() != null ||
            TransportPrivacy.isRelayActive()
        Log.w(
            "HttpFetcher",
            "GET $url failed to connect" +
                if (viaPrivacyRoute) " (privacy route active — no direct fallback)" else "",
            e
        )
        null
    }

    /** A stream that closes the whole [Response] with it (pool release). */
    private fun ownedStream(response: Response): InputStream =
        object : FilterInputStream(response.body.requireStream()) {
            override fun close() {
                try {
                    super.close()
                } finally {
                    response.close()
                }
            }
        }

    private fun ResponseBody?.stringOrEmpty(): String = try {
        this?.string() ?: ""
    } catch (_: java.io.IOException) {
        SourceRequestStatus.record(GateOutcome.Unavailable)
        ""
    }

    private fun ResponseBody?.requireStream(): InputStream =
        this?.byteStream() ?: throw IllegalStateException("empty body")

    private companion object {
        private const val HTTP_OK = 200
        private const val HTTP_PARTIAL = 206
    }

    /**
     * ADR-0024 — the ranged variant of a binary response: [status] is 200
     * (whole body) or 206 (a slice), [contentRange] carries the upstream's
     * own `bytes s-e/total` header verbatim when it sent one.
     */
    class RangeResponse(
        val stream: InputStream,
        val status: Int,
        val contentLength: Long?,
        val contentRange: String?,
        val contentType: String?,
        val etag: String? = null
    )
}

internal suspend fun readConditionalText(call: okhttp3.Call, maxBytes: Int): String? =
    kotlinx.coroutines.suspendCancellableCoroutine { continuation ->
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : okhttp3.Callback {
            override fun onFailure(call: okhttp3.Call, e: java.io.IOException) {
                continuation.resumeWith(Result.success(null))
            }

            override fun onResponse(call: okhttp3.Call, response: Response) {
                val text = runCatching {
                    response.use {
                        val body = it.body ?: return@use null
                        if (it.code != 200 || body.contentLength() > maxBytes) return@use null
                        BoundedBodyReader.read(body.byteStream(), Charsets.UTF_8, maxBytes)
                    }
                }.getOrNull()
                continuation.resumeWith(Result.success(text))
            }
        })
    }
