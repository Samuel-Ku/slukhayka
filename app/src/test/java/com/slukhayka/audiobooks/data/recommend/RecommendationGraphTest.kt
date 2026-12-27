package com.slukhayka.audiobooks.data.recommend

import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Files

class RecommendationGraphTest {
    private val now = 1_000_000L
    private fun artifact() = """{"schemaVersion":1,"model":"minishlab/potion-multilingual-128M",
        "revision":"${"a".repeat(40)}","catalogSha256":"${"b".repeat(64)}",
        "generatedAt":1000000,"expiresAt":87400000,
        "workKeys":["seed","target","noise"],"neighbors":[[[1,0.9]],[[0,0.9]],[]]}"""

    private val signature = "test-signature"
    private val verify: (String, String) -> Boolean = { _, signed -> signed == signature }

    private fun expectedTag(body: String): String {
        val digest = java.security.MessageDigest.getInstance("SHA-256").digest(body.toByteArray())
            .joinToString("") { "%02x".format(it) }
        return "W/\"$digest\""
    }

    @Test fun `graph supplies semantic match without lexical overlap`() {
        val wire = javaClass.getResource("/recommend/content-graph.json")!!.readText()
        val graph = PrecomputedRecommendationGraph.parse(wire, now)!!
        val candidates = listOf(RecommendationEngine.Candidate("target", "Невідома назва"),
            RecommendationEngine.Candidate("noise", "Друга назва"))
        val result = LocalRecommendationRanker().rank(candidates,
            listOf(RecommendationEngine.Signal("seed", "Інший заголовок", weight = 1.0)),
            nowEpochMs = now, topN = 1, contentGraph = graph)
        assertEquals("target", result.single().candidate.id)
        assertEquals("Інший заголовок", result.single().reasonTitle)
    }

    @Test fun `invalid graphs cannot enter ranking`() {
        val bad = listOf(
            artifact().replace("\"schemaVersion\":1", "\"schemaVersion\":2"),
            artifact().replace("87400000", now.toString()),
            artifact().replace("87400000", (now + 8 * 86_400_000L).toString()),
            artifact().replace("a".repeat(40), "main"),
            artifact().replace("target", "seed"),
            artifact().replace("1,0.9", "0,0.9"),
            artifact().replace("1,0.9", "99,0.9"),
            artifact().replace("1,0.9", "1,1.5"))
        bad.forEach { assertNull(PrecomputedRecommendationGraph.parse(it.toString(), now)) }
        assertNull(PrecomputedRecommendationGraph.parse(artifact().toString(), now + 86_400_000L))
    }

    @Test fun `store keeps good cache on failure and throttles across restarts`() = kotlinx.coroutines.runBlocking {
        val directory = Files.createTempDirectory("recommend-graph").toFile()
        try {
            var time = now
            var bodies = 0
            val fetch: suspend (String, Int, String?) -> String? = { _, _, _ ->
                bodies++
                if (bodies == 1) SignedGraphEnvelope.encode(
                    artifact().replace("87400000", (now + 3 * 86_400_000L).toString()), signature)
                else "broken"
            }
            fun store() = RecommendationGraphStore(directory, "https://example.org/graph.json",
                verify, fetch) { time }
            assertNotNull(store().refresh())
            assertNotNull(store().refresh())
            assertEquals(1, bodies)
            time += 86_400_001L
            assertNotNull(store().refresh())
            assertEquals(2, bodies)
            time += 4 * 86_400_000L
            assertNull(store().refresh())
        } finally { directory.deleteRecursively() }
    }

    @Test fun `offline visits preserve the daily attempt and only fresh verified graphs send a validator`() = kotlinx.coroutines.runBlocking {
        val directory = Files.createTempDirectory("graph-network").toFile()
        try {
            var time = now
            val body = artifact().replace("87400000", (now + 3 * DAY_MS).toString())
            val tags = mutableListOf<String?>()
            fun store() = RecommendationGraphStore(directory, "https://example.org/graph", verify,
                { _, _, tag ->
                    tags.add(tag)
                    if (tags.size == 1) SignedGraphEnvelope.encode(body, signature) else null
                }) { time }
            assertNull(store().refresh(allowNetwork = false))
            assertTrue(tags.isEmpty())
            assertNotNull(store().refresh())
            time += DAY_MS
            assertNotNull(store().refresh(allowNetwork = false))
            assertEquals(1, tags.size)
            assertNotNull(store().refresh())
            assertEquals(listOf(null, expectedTag(body)), tags)
            time += 2 * DAY_MS
            assertNull(store().refresh())
            assertEquals(3, tags.size)
            assertNull(tags.last())
        } finally { directory.deleteRecursively() }
    }

    @Test fun `power loss cancels a stalled update and retains the offline graph without retrying`() = runTest {
        val directory = Files.createTempDirectory("graph-charging").toFile()
        try {
            var time = now
            val body = artifact().replace("87400000", (now + 3 * DAY_MS).toString())
            var calls = 0
            var cancelled = false
            val store = RecommendationGraphStore(directory, "https://example.org/graph", verify,
                { _, _, _ ->
                    if (++calls == 1) SignedGraphEnvelope.encode(body, signature)
                    else try { awaitCancellation() } finally { cancelled = true }
                }) { time }
            val cached = store.refresh()!!
            time += DAY_MS
            val allowed = MutableStateFlow(false)
            val snapshots = mutableListOf<PrecomputedRecommendationGraph?>()
            val observer = launch { store.observe(allowed) { snapshots.add(it) } }
            advanceUntilIdle()
            assertSame(cached, snapshots.last())
            assertEquals(1, calls)
            allowed.value = true
            advanceUntilIdle()
            assertEquals(2, calls)
            allowed.value = false
            advanceUntilIdle()
            assertTrue(cancelled)
            allowed.value = true
            advanceUntilIdle()
            assertEquals(2, calls)
            assertTrue(snapshots.all { it === cached })
            observer.cancelAndJoin()
        } finally { directory.deleteRecursively() }
    }

    @Test fun `an older signed download cannot roll back a fresh graph`() = kotlinx.coroutines.runBlocking {
        val directory = Files.createTempDirectory("graph-rollback").toFile()
        try {
            var time = now
            var body = artifact().replace("87400000", (now + 3 * DAY_MS).toString())
            fun store() = RecommendationGraphStore(directory, "https://example.org/graph", verify,
                { _, _, _ -> SignedGraphEnvelope.encode(body, signature) }) { time }
            assertEquals(now, store().refresh()!!.generatedAt)
            time += DAY_MS
            body = body.replace("1000000", "999999")
            assertEquals(now, store().refresh()!!.generatedAt)
            assertEquals(now, store().refresh(allowNetwork = false)!!.generatedAt)
        } finally { directory.deleteRecursively() }
    }

    @Test fun `invalid signature never replaces the cached graph`() = kotlinx.coroutines.runBlocking {
        val directory = Files.createTempDirectory("recommend-signature").toFile()
        try {
            var time = now
            var signed = signature
            val fetch: suspend (String, Int, String?) -> String? = { _, _, _ ->
                SignedGraphEnvelope.encode(artifact().replace("87400000", "604800000"), signed)
            }
            fun store() = RecommendationGraphStore(directory, "https://example.org/graph.json",
                verify, fetch) { time }
            assertNotNull(store().refresh())
            val accepted = java.io.File(directory, "content-graph.signed.json").readText()
            signed = "attacker"
            time += 86_400_001L
            assertNotNull("the good cache must survive a bad signature", store().refresh())
            assertEquals(accepted, java.io.File(directory, "content-graph.signed.json").readText())
        } finally { directory.deleteRecursively() }
    }

    @Test fun `pending update cannot destroy the last complete cached envelope`() = kotlinx.coroutines.runBlocking {
        val directory = Files.createTempDirectory("recommend-atomic").toFile()
        try {
            val envelope = SignedGraphEnvelope.encode(artifact(), signature)
            val store = RecommendationGraphStore(directory, "https://example.org/graph.json", verify,
                { _, _, _ -> envelope }) { now }
            assertNotNull(store.refresh())
            // Simulate interruption after staging the next version but before the single rename.
            java.io.File(directory, "content-graph.signed.tmp").writeText("incomplete update")
            val offline = RecommendationGraphStore(directory, "", verify, { _, _, _ -> error("network") }) { now }
            assertNotNull(offline.refresh())
            assertEquals(envelope, java.io.File(directory, "content-graph.signed.json").readText())
        } finally { directory.deleteRecursively() }
    }

    @Test fun `old detached cache remains readable during migration`() = kotlinx.coroutines.runBlocking {
        val directory = Files.createTempDirectory("recommend-legacy").toFile()
        try {
            val body = artifact() + "\n"
            java.io.File(directory, "content-graph.json").writeText(body)
            java.io.File(directory, "content-graph.json.sig").writeText(signature)
            val store = RecommendationGraphStore(directory, "", verify, { _, _, _ -> error("network") }) { now }
            assertNotNull(store.refresh())
            val tags = mutableListOf<String?>()
            val restarted = RecommendationGraphStore(directory, "https://example.org/graph.json", verify,
                { _, _, tag -> tags.add(tag); null }) { now }
            assertEquals(now, restarted.refresh()!!.generatedAt)
            assertEquals(listOf(expectedTag(body)), tags)
        } finally { directory.deleteRecursively() }
    }

    @Test fun `envelope round trip preserves exact signed graph text`() {
        val body = artifact() + "\n"
        val encoded = SignedGraphEnvelope.encode(body, signature)
        val decoded = SignedGraphEnvelope.decode(encoded)!!
        assertEquals(body, decoded.graph)
        assertEquals(signature, decoded.signature)
        assertNull(SignedGraphEnvelope.decode(body))
        assertNull(SignedGraphEnvelope.decode(encoded.replace("\"formatVersion\":1", "\"formatVersion\":2")))
    }

    @Test fun `unsigned cached graph is ignored`() = kotlinx.coroutines.runBlocking {
        val directory = Files.createTempDirectory("recommend-unsigned").toFile()
        try {
            directory.mkdirs()
            java.io.File(directory, "content-graph.json").writeText(artifact())
            val graph = RecommendationGraphStore(directory, "", verify, { _, _, _ -> null }) { now }.refresh()
            assertNull(graph)
        } finally { directory.deleteRecursively() }
    }

    @Test fun `unset endpoint never makes network request`() = kotlinx.coroutines.runBlocking {
        val directory = Files.createTempDirectory("recommend-no-endpoint").toFile()
        try {
            assertNull(RecommendationGraphStore(directory, "", verify, { _, _, _ -> error("network") }) { now }.refresh())
        } finally { directory.deleteRecursively() }
    }
}
