package com.slukhayka.audiobooks.data.recommend

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okio.ByteString.Companion.encodeUtf8
import java.io.File
import java.io.FileOutputStream
import java.net.URI

/**
 * Call on IO. One bounded public request per day, no per-book requests or uploads.
 *
 * Both the fetched and the cached graph must carry a valid pinned signature;
 * an unsigned, tampered or missing-signature artifact never replaces the good
 * cache. A blank endpoint makes no network request at all.
 */
class RecommendationGraphStore(
    private val directory: File,
    private val url: String,
    private val verify: (body: String, signature: String) -> Boolean,
    private val fetch: suspend (String, Int, String?) -> String?,
    private val clock: () -> Long = System::currentTimeMillis
) {
    private val snapshot get() = File(directory, "content-graph.signed.json")
    private val attempt get() = File(directory, "content-graph-attempt.txt")

    // This store owns its cache. Retain only the verified parsed snapshot; another
    // instance/process revalidates disk. Every use still checks the snapshot TTL.
    private var cacheLoaded = false
    private var acceptedGraph: PrecomputedRecommendationGraph? = null

    private val lock = Mutex()
    private var validator: String? = null

    /** Publish the verified local copy immediately. A route or power change cancels a pending GET. */
    internal suspend fun observe(conditions: Flow<Boolean>, publish: (PrecomputedRecommendationGraph?) -> Unit) {
        publish(refresh(allowNetwork = false))
        conditions.collectLatest { allowed -> publish(refresh(allowNetwork = allowed)) }
    }

    suspend fun refresh(allowNetwork: Boolean = true): PrecomputedRecommendationGraph? = lock.withLock {
        val now = clock()
        if (!cacheLoaded) {
            acceptedGraph = runCatching { cachedGraph(now) }.getOrNull()
            cacheLoaded = true
        }
        acceptedGraph = acceptedGraph?.takeIf { it.isFresh(now) }
        val cached = acceptedGraph
        val safeUrl = runCatching {
            URI(url).let { it.scheme == "https" && !it.host.isNullOrBlank() && it.userInfo == null }
        }.getOrDefault(false)
        if (!allowNetwork || !safeUrl) return cached
        val lastAttempt = runCatching { attempt.readText().toLong() }.getOrDefault(0L)
        if (lastAttempt > 0 && now >= lastAttempt && now - lastAttempt < 86_400_000L) return cached
        return runCatching {
            currentCoroutineContext().ensureActive()
            directory.mkdirs()
            // Persist before HTTP so a dead endpoint cannot cause a request at every launch.
            attempt.writeText(now.toString())
            currentCoroutineContext().ensureActive()
            val envelope = fetch(url, SignedGraphEnvelope.MAX_BYTES, validator.takeIf { cached != null })
            currentCoroutineContext().ensureActive()
            val receivedAt = clock()
            val fallback = cached?.takeIf { it.isFresh(receivedAt) }
            if (envelope == null) return fallback
            val payload = SignedGraphEnvelope.decode(envelope) ?: return fallback
            if (!verify(payload.graph, payload.signature)) return fallback
            val graph = PrecomputedRecommendationGraph.parse(payload.graph, receivedAt) ?: return fallback
            if (fallback != null && graph.generatedAt <= fallback.generatedAt) return fallback
            currentCoroutineContext().ensureActive()
            replace(envelope)
            validator = graphValidator(payload.graph)
            acceptedGraph = graph
            graph
        }.getOrElse {
            if (it is CancellationException) throw it
            cached?.takeIf { graph -> graph.isFresh(clock()) }
        }
    }

    // A re-signature alone does not change the public graph. Never echo a server-assigned device tag.
    private fun graphValidator(body: String) = "W/\"${body.encodeUtf8().sha256().hex()}\""

    private fun cachedGraph(now: Long): PrecomputedRecommendationGraph? {
        if (snapshot.isFile) {
            if (snapshot.length() !in 1..SignedGraphEnvelope.MAX_BYTES.toLong()) return null
            val payload = SignedGraphEnvelope.decode(snapshot.readText()) ?: return null
            if (!verify(payload.graph, payload.signature)) return null
            return PrecomputedRecommendationGraph.parse(payload.graph, now)?.also { validator = graphValidator(payload.graph) }
        }
        // Read-only migration: older APKs stored a raw graph and a detached signature.
        val legacy = File(directory, "content-graph.json")
        val signature = File(directory, "content-graph.json.sig")
        if (legacy.length() !in 1..PrecomputedRecommendationGraph.MAX_BYTES.toLong() ||
            signature.length() !in 1..4096L) return null
        val body = legacy.readText()
        if (!verify(body, signature.readText())) return null
        return PrecomputedRecommendationGraph.parse(body, now)?.also { validator = graphValidator(body) }
    }

    private fun replace(envelope: String) {
        val temporary = File(directory, "content-graph.signed.tmp")
        FileOutputStream(temporary).use { stream ->
            stream.write(envelope.toByteArray(Charsets.UTF_8))
            stream.fd.sync()
        }
        // Both values move together. Failure before this rename leaves the old snapshot intact.
        check(temporary.renameTo(snapshot))
    }
}
