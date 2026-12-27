package com.slukhayka.audiobooks.data.listening

import com.slukhayka.audiobooks.data.db.PlaybackProgressEntity
import com.slukhayka.audiobooks.data.identity.FakeListenerIdentity
import com.slukhayka.audiobooks.data.identity.ListenerIdentity
import com.slukhayka.audiobooks.data.identity.ListenerProfile
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * ADR-0051 (spec-43 T6) — the controller over pure fakes: pull-before-resume,
 * throttled push-after-save, the local-profile guard and the toggle. No
 * Android, no Firebase, no Room (prior art: the identity seam's JVM fakes).
 */
class ProgressSyncControllerTest {

    private class FakeMirror : ProgressMirror {
        val rows = mutableMapOf<String, PlaybackProgressEntity>()
        private val editionToBook = mutableMapOf<String, String>()
        var appliedCount = 0
        var beforeRead: () -> Unit = {}
        var beforeApply: suspend () -> Unit = {}

        fun seed(bookId: String, editionId: String, entity: PlaybackProgressEntity) {
            editionToBook[editionId] = bookId
            rows[editionId] = entity
        }

        override suspend fun editionIdForSync(bookId: String): String =
            editionToBook.entries.firstOrNull { it.value == bookId }?.key
                ?: error("no edition seeded for $bookId")

        override suspend fun progressByEdition(editionId: String): PlaybackProgressEntity? {
            beforeRead()
            return rows[editionId]
        }

        override suspend fun applyRemoteProgress(
            bookId: String,
            state: RemoteListeningState,
            nowMs: Long
        ) {
            beforeApply()
            appliedCount++
            rows[state.editionId] = PlaybackProgressEntity(
                editionId = state.editionId,
                bookId = bookId,
                currentChapterIndex = state.chapterIndex,
                currentPositionSeconds = state.positionSeconds,
                lastListenedAt = nowMs,
                isCompleted = state.isCompleted,
                lastPausedAtEpochMs = null,
                preferredSpeed = state.preferredSpeed
            )
        }
    }

    private class FakeLedger : ProgressSyncLedger {
        val synced = mutableMapOf<Pair<String, String>, Long>()
        val attempts = mutableMapOf<Pair<String, String>, Long>()
        override fun lastSyncedServerMs(uid: String, editionId: String): Long? = synced[uid to editionId]
        override fun recordSyncedServerMs(uid: String, editionId: String, serverMs: Long) {
            synced[uid to editionId] = serverMs
        }
        override fun lastPushAttemptMs(uid: String, editionId: String): Long? = attempts[uid to editionId]
        override fun recordPushAttempt(uid: String, editionId: String, atMs: Long) {
            attempts[uid to editionId] = atMs
        }
    }

    private class FakeStore : ListenerProgressSyncStore {
        val pushed = mutableListOf<RemoteListeningState>()
        var cloud: Map<String, Map<String, Any>> = emptyMap()
        var pushStamp: Long? = 9000L
        var afterFetch: () -> Unit = {}
        var beforeStamp: () -> Unit = {}
        private var writtenFields = emptyMap<String, Any>()
        var overwriteBeforeStamp: Map<String, Any>? = null

        /**
         * A transport that never answers — the device-with-no-DNS case the
         * bounded pull exists for. Null means "answer normally".
         */
        var fetchDelayMs: Long? = null

        override suspend fun fetchDocument(documentId: String): Map<String, Any>? {
            fetchDelayMs?.let { delay(it) }
            afterFetch()
            return cloud[documentId]
        }
        override suspend fun writeDocument(documentId: String, fields: Map<String, Any>): Boolean {
            writtenFields = fields
            pushed += ProgressSyncCodec.fromDocument(
                fields + mapOf(ProgressSyncCodec.FIELD_UPDATED_AT to (pushStamp ?: 0L))
            )!!
            return true
        }
        override suspend fun readServerUpdatedAtMs(documentId: String, expectedFields: Map<String, Any>): Long? {
            beforeStamp()
            val stamp = pushStamp ?: return null
            return confirmedListeningWriteStamp(overwriteBeforeStamp ?: (writtenFields + (ProgressSyncCodec.FIELD_UPDATED_AT to stamp)), expectedFields)
        }
    }

    /** The offline bootstrap profile: uid starts with `local-`, nothing may upload. */
    private class LocalOnlyFake : ListenerIdentity {
        override suspend fun ensure() = ListenerProfile("local-offline", "Слухач")
        override suspend fun current() = null
        override suspend fun setNickname(nickname: String) {}
        override suspend fun recoveryCode(): String? = null
        override suspend fun restoreFromCode(code: String): ListenerProfile? = null
    }

    private fun seededMirror(): Pair<FakeMirror, String> {
        val mirror = FakeMirror()
        mirror.seed(
            bookId = "book-1",
            editionId = "ed-1",
            entity = PlaybackProgressEntity(
                editionId = "ed-1",
                bookId = "book-1",
                currentChapterIndex = 0,
                currentPositionSeconds = 10L
            )
        )
        return mirror to "book-1"
    }

    /** The document key the controller will really use for this fake identity. */
    private fun keyFor(identity: ListenerIdentity, editionId: String = "ed-1"): String =
        runBlocking { ProgressSyncPolicy.documentId(identity.ensure().uid, editionId) }

    @Test
    fun `a newer cloud state lands before resume and becomes the sync point`() = runBlocking {
        val (mirror, bookId) = seededMirror()
        val ledger = FakeLedger()
        val identity = FakeListenerIdentity(kotlin.random.Random(1))
        val store = FakeStore().apply {
            cloud = mapOf(
                keyFor(identity) to mapOf(
                    ProgressSyncCodec.FIELD_EDITION_ID to "ed-1",
                    ProgressSyncCodec.FIELD_CHAPTER_INDEX to 4L,
                    ProgressSyncCodec.FIELD_POSITION_SECONDS to 500L,
                    ProgressSyncCodec.FIELD_IS_COMPLETED to false,
                    ProgressSyncCodec.FIELD_PREFERRED_SPEED to 1.5f,
                    ProgressSyncCodec.FIELD_UPDATED_AT to 7000L
                )
            )
        }
        val controller = ProgressSyncController(
            identity = identity,
            mirror = mirror,
            store = store,
            ledger = ledger
        )

        controller.pullBeforeResume(bookId)

        val row = mirror.rows["ed-1"]
        assertNotNull(row)
        assertEquals(4, row!!.currentChapterIndex)
        assertEquals(500L, row.currentPositionSeconds)
        assertEquals(1.5f, row.preferredSpeed)
        assertNull(row.lastPausedAtEpochMs) // Smart Rewind stays THIS device's business
        assertEquals(7000L, ledger.synced.values.singleOrNull())
    }

    @Test
    fun `an already-seen cloud state never rewrites the local row`() = runBlocking {
        val (mirror, bookId) = seededMirror()
        val ledger = FakeLedger()
        val identity = FakeListenerIdentity(kotlin.random.Random(1))
        ledger.recordSyncedServerMs(identity.ensure().uid, "ed-1", 7000L)
        val store = FakeStore().apply {
            cloud = mapOf(
                keyFor(identity) to mapOf(
                    ProgressSyncCodec.FIELD_EDITION_ID to "ed-1",
                    ProgressSyncCodec.FIELD_CHAPTER_INDEX to 4L,
                    ProgressSyncCodec.FIELD_POSITION_SECONDS to 500L,
                    ProgressSyncCodec.FIELD_IS_COMPLETED to false,
                    ProgressSyncCodec.FIELD_UPDATED_AT to 7000L
                )
            )
        }
        val controller = ProgressSyncController(
            identity = identity,
            mirror = mirror,
            store = store,
            ledger = ledger
        )

        controller.pullBeforeResume(bookId)

        assertEquals(0, mirror.appliedCount)
        assertEquals(10L, mirror.rows["ed-1"]!!.currentPositionSeconds)
    }

    @Test
    fun `honest moments push at once, periodic ticks ride the pacing window`() = runBlocking {
        var clock = 100_000L
        val (mirror, bookId) = seededMirror()
        val ledger = FakeLedger()
        val store = FakeStore()
        val controller = ProgressSyncController(
            identity = FakeListenerIdentity(kotlin.random.Random(1)),
            mirror = mirror,
            store = store,
            ledger = ledger,
            nowMs = { clock }
        )

        controller.pushAfterSave(bookId, immediate = true)
        assertEquals(1, store.pushed.size)
        assertEquals(10L, store.pushed.first().positionSeconds) // the seeded local truth

        // A periodic tick right after the pause: inside the window, refused.
        clock += 5_000L
        controller.pushAfterSave(bookId, immediate = false)
        assertEquals(1, store.pushed.size)

        // Past the window: goes.
        clock += ProgressSyncPolicy.MIN_PUSH_INTERVAL_MS
        controller.pushAfterSave(bookId, immediate = false)
        assertEquals(2, store.pushed.size)
        // And its accepted server stamp became the new sync point.
        assertEquals(9000L, ledger.synced.values.singleOrNull())
    }

    @Test
    fun `the switch off means nothing reaches the wire`() = runBlocking {
        val (mirror, bookId) = seededMirror()
        val store = FakeStore()
        val controller = ProgressSyncController(
            identity = FakeListenerIdentity(kotlin.random.Random(1)),
            mirror = mirror,
            store = store,
            ledger = FakeLedger(),
            isEnabled = { false }
        )

        controller.pullBeforeResume(bookId)
        controller.pushAfterSave(bookId, immediate = true)

        assertTrue(store.pushed.isEmpty())
        assertTrue(store.cloud.isEmpty())
    }

    @Test
    fun `a local-only bootstrap profile never uploads`() = runBlocking {
        val (mirror, bookId) = seededMirror()
        val store = FakeStore()
        val controller = ProgressSyncController(
            identity = LocalOnlyFake(),
            mirror = mirror,
            store = store,
            ledger = FakeLedger()
        )

        controller.pullBeforeResume(bookId)
        controller.pushAfterSave(bookId, immediate = true)

        assertFalse(store.pushed.isNotEmpty())
    }

    @Test
    fun `no firebase store means both paths are no-ops`() = runBlocking {
        val (mirror, bookId) = seededMirror()
        val controller = ProgressSyncController(
            identity = FakeListenerIdentity(kotlin.random.Random(1)),
            mirror = mirror,
            store = null,
            ledger = FakeLedger()
        )

        controller.pullBeforeResume(bookId)
        controller.pushAfterSave(bookId, immediate = true)

        assertEquals(0, mirror.appliedCount)
    }

    @Test
    fun `a cloud that never answers never holds the resume`() = runBlocking {
        val (mirror, bookId) = seededMirror()
        val ledger = FakeLedger()
        val identity = FakeListenerIdentity(kotlin.random.Random(1))
        val store = FakeStore().apply {
            // The phone-with-no-DNS case: the transport is reachable as a call
            // but the answer never arrives.
            fetchDelayMs = 60_000L
            cloud = mapOf(keyFor(identity) to newerCloudRow())
        }
        val controller = ProgressSyncController(
            identity = identity,
            mirror = mirror,
            store = store,
            ledger = ledger,
            pullBudgetMs = 100L
        )

        val startedAt = System.nanoTime()
        controller.pullBeforeResume(bookId)
        val elapsedMs = (System.nanoTime() - startedAt) / 1_000_000

        // The resume gets the local row, and it gets it now: the play tap is
        // never hostage to a cloud that does not answer.
        assertTrue("the pull waited ${elapsedMs}ms", elapsedMs < 5_000)
        assertEquals(0, mirror.appliedCount)
        assertEquals(10L, mirror.rows["ed-1"]!!.currentPositionSeconds)
        assertNull(ledger.synced.values.singleOrNull())
    }

    @Test
    fun `a slow cloud that answers inside the budget still lands`() = runBlocking {
        val (mirror, bookId) = seededMirror()
        val ledger = FakeLedger()
        val identity = FakeListenerIdentity(kotlin.random.Random(1))
        val store = FakeStore().apply {
            fetchDelayMs = 20L
            cloud = mapOf(keyFor(identity) to newerCloudRow())
        }
        val controller = ProgressSyncController(
            identity = identity,
            mirror = mirror,
            store = store,
            ledger = ledger,
            pullBudgetMs = 1_000L
        )

        controller.pullBeforeResume(bookId)

        assertEquals(1, mirror.appliedCount)
        assertEquals(500L, mirror.rows["ed-1"]!!.currentPositionSeconds)
        assertEquals(7000L, ledger.synced.values.singleOrNull())
    }

    @Test
    fun `switch off during local read prevents upload and preserves progress`() = runBlocking {
        var enabled = true
        val (mirror, bookId) = seededMirror()
        mirror.beforeRead = { enabled = false }
        val store = FakeStore()
        val controller = ProgressSyncController(
            FakeListenerIdentity(), mirror, store, FakeLedger(), isEnabled = { enabled }
        )

        controller.pushAfterSave(bookId, immediate = true)

        assertTrue(store.pushed.isEmpty())
        assertEquals(10L, mirror.rows["ed-1"]!!.currentPositionSeconds)
    }

    @Test
    fun `logout during local read prevents upload`() = runBlocking {
        val identity = FakeListenerIdentity()
        val (mirror, bookId) = seededMirror()
        mirror.beforeRead = identity::reset
        val store = FakeStore()
        val controller = ProgressSyncController(identity, mirror, store, FakeLedger())

        controller.pushAfterSave(bookId, immediate = true)

        assertTrue(store.pushed.isEmpty())
        assertNull(identity.current())
    }

    @Test
    fun `logout during pull preserves local progress and sync ledger`() = runBlocking {
        val identity = FakeListenerIdentity()
        val (mirror, bookId) = seededMirror()
        val ledger = FakeLedger()
        val store = FakeStore().apply {
            cloud = mapOf(keyFor(identity) to newerCloudRow())
            afterFetch = identity::reset
        }
        val controller = ProgressSyncController(identity, mirror, store, ledger)

        controller.pullBeforeResume(bookId)

        assertEquals(10L, mirror.rows["ed-1"]!!.currentPositionSeconds)
        assertEquals(0, mirror.appliedCount)
        assertTrue(ledger.synced.isEmpty())
    }

    @Test
    fun `switch off after dispatched write does not advance sync ledger`() = runBlocking {
        var enabled = true
        val (mirror, bookId) = seededMirror()
        val ledger = FakeLedger()
        val store = FakeStore().apply { beforeStamp = { enabled = false } }
        val controller = ProgressSyncController(
            FakeListenerIdentity(), mirror, store, ledger, isEnabled = { enabled }
        )

        controller.pushAfterSave(bookId, immediate = true)
        controller.pushAfterSave(bookId, immediate = true)

        assertEquals(1, store.pushed.size)
        assertTrue(ledger.synced.isEmpty())
        assertEquals(10L, mirror.rows["ed-1"]!!.currentPositionSeconds)
    }

    @Test
    fun `slow current identity stays within the resume budget`() = runBlocking {
        val backing = FakeListenerIdentity()
        val identity = object : ListenerIdentity by backing {
            override suspend fun current(): ListenerProfile? {
                delay(60_000L)
                return backing.current()
            }
        }
        val (mirror, bookId) = seededMirror()
        val controller = ProgressSyncController(
            identity, mirror, FakeStore(), FakeLedger(), pullBudgetMs = 50L
        )
        val startedAt = System.nanoTime()

        controller.pullBeforeResume(bookId)

        assertTrue((System.nanoTime() - startedAt) / 1_000_000 < 5_000L)
        assertEquals(10L, mirror.rows["ed-1"]!!.currentPositionSeconds)
        assertEquals(0, mirror.appliedCount)
    }

    /** The «started on the phone» row every pull test offers the resume. */
    private fun newerCloudRow(): Map<String, Any> = mapOf(
        ProgressSyncCodec.FIELD_EDITION_ID to "ed-1",
        ProgressSyncCodec.FIELD_CHAPTER_INDEX to 4L,
        ProgressSyncCodec.FIELD_POSITION_SECONDS to 500L,
        ProgressSyncCodec.FIELD_IS_COMPLETED to false,
        ProgressSyncCodec.FIELD_PREFERRED_SPEED to 1.5f,
        ProgressSyncCodec.FIELD_UPDATED_AT to 7000L
    )
    private class SwitchingIdentity : ListenerIdentity by FakeListenerIdentity() {
        var profile = ListenerProfile("account-a", "A")
        override suspend fun ensure() = profile
        override suspend fun current() = profile
        fun switchToB() { profile = ListenerProfile("account-b", "B") }
    }

    @Test
    fun `another account gets its own pull watermark and periodic push window`() = runBlocking {
        val identity = SwitchingIdentity()
        val (mirror, bookId) = seededMirror()
        val ledger = FakeLedger()
        val store = FakeStore()
        val controller = ProgressSyncController(identity, mirror, store, ledger, nowMs = { 100_000L })
        controller.pushAfterSave(bookId, immediate = false)
        assertEquals(1, store.pushed.size)
        assertEquals(9000L, ledger.lastSyncedServerMs("account-a", "ed-1"))

        identity.switchToB()
        store.cloud = mapOf(keyFor(identity) to newerCloudRow())
        controller.pullBeforeResume(bookId)
        assertEquals(1, mirror.appliedCount)
        assertEquals(7000L, ledger.lastSyncedServerMs("account-b", "ed-1"))
        controller.pushAfterSave(bookId, immediate = false)
        assertEquals(2, store.pushed.size)
        assertEquals(100_000L, ledger.lastPushAttemptMs("account-a", "ed-1"))
        assertEquals(100_000L, ledger.lastPushAttemptMs("account-b", "ed-1"))
    }

    @Test
    fun `account switch during fetch discards the old accounts response`() = runBlocking {
        val identity = SwitchingIdentity()
        val (mirror, bookId) = seededMirror()
        val ledger = FakeLedger()
        val store = FakeStore().apply {
            cloud = mapOf(keyFor(identity) to newerCloudRow())
            afterFetch = identity::switchToB
        }
        ProgressSyncController(identity, mirror, store, ledger).pullBeforeResume(bookId)
        assertEquals(0, mirror.appliedCount)
        assertTrue(ledger.synced.isEmpty())
    }

    @Test
    fun `account switch before server acknowledgement cannot mark the new account synced`() = runBlocking {
        val identity = SwitchingIdentity()
        val (mirror, bookId) = seededMirror()
        val ledger = FakeLedger()
        val store = FakeStore().apply { beforeStamp = identity::switchToB }
        ProgressSyncController(identity, mirror, store, ledger, nowMs = { 100_000L })
            .pushAfterSave(bookId, immediate = false)
        assertEquals(1, store.pushed.size)
        assertTrue(ledger.synced.isEmpty())
        assertEquals(100_000L, ledger.lastPushAttemptMs("account-a", "ed-1"))
        assertNull(ledger.lastPushAttemptMs("account-b", "ed-1"))
    }

    @Test
    fun `slow final identity recheck remains inside the resume budget`() = runBlocking {
        val backing = SwitchingIdentity()
        var reads = 0
        val identity = object : ListenerIdentity by backing {
            override suspend fun current(): ListenerProfile {
                if (++reads > 1) delay(10_000L)
                return backing.profile
            }
        }
        val (mirror, bookId) = seededMirror()
        val ledger = FakeLedger()
        val store = FakeStore().apply { cloud = mapOf(keyFor(identity) to newerCloudRow()) }
        val controller = ProgressSyncController(identity, mirror, store, ledger, pullBudgetMs = 50L)
        kotlinx.coroutines.withTimeout(2_000L) { controller.pullBeforeResume(bookId) }
        assertEquals(0, mirror.appliedCount)
        assertTrue(ledger.synced.isEmpty())
    }

    @Test
    fun `newer push during final identity recheck prevents applying the older pull`() = runBlocking {
        val backing = SwitchingIdentity()
        val (mirror, bookId) = seededMirror()
        val ledger = FakeLedger()
        val store = FakeStore().apply { cloud = mapOf(keyFor(backing) to newerCloudRow()) }
        lateinit var controller: ProgressSyncController
        var reads = 0
        val identity = object : ListenerIdentity by backing {
            override suspend fun current(): ListenerProfile {
                if (++reads == 2) controller.pushAfterSave(bookId, immediate = true)
                return backing.profile
            }
        }
        controller = ProgressSyncController(identity, mirror, store, ledger)
        controller.pullBeforeResume(bookId)
        assertEquals(1, store.pushed.size)
        assertEquals(0, mirror.appliedCount)
        assertEquals(10L, mirror.rows["ed-1"]!!.currentPositionSeconds)
        assertEquals(9000L, ledger.lastSyncedServerMs("account-a", "ed-1"))
    }

    @Test
    fun `newer push during third identity check cannot be overwritten by the earlier pull`() = runBlocking {
        val backing = SwitchingIdentity()
        val (mirror, bookId) = seededMirror()
        val ledger = FakeLedger()
        val store = FakeStore().apply { cloud = mapOf(keyFor(backing) to newerCloudRow()) }
        lateinit var controller: ProgressSyncController
        var reads = 0
        val identity = object : ListenerIdentity by backing {
            override suspend fun current(): ListenerProfile {
                if (++reads == 3) controller.pushAfterSave(bookId, immediate = true)
                return backing.profile
            }
        }
        controller = ProgressSyncController(identity, mirror, store, ledger)
        controller.pullBeforeResume(bookId)
        assertEquals(1, store.pushed.size)
        assertEquals(0, mirror.appliedCount)
        assertEquals(10L, mirror.rows["ed-1"]!!.currentPositionSeconds)
        assertEquals(9000L, ledger.lastSyncedServerMs("account-a", "ed-1"))
    }

    @Test
    fun `older pull returning from local apply cannot replace a newer acknowledged stamp`() = runBlocking {
        val identity = SwitchingIdentity()
        val (mirror, bookId) = seededMirror()
        val ledger = FakeLedger()
        val store = FakeStore().apply { cloud = mapOf(keyFor(identity) to newerCloudRow()) }
        val controller = ProgressSyncController(identity, mirror, store, ledger)
        mirror.beforeApply = { controller.pushAfterSave(bookId, immediate = true) }
        controller.pullBeforeResume(bookId)
        assertEquals(1, mirror.appliedCount)
        assertEquals(1, store.pushed.size)
        assertEquals(9000L, ledger.lastSyncedServerMs("account-a", "ed-1"))
    }

    @Test
    fun `older push acknowledgement cannot replace a newer successful stamp`() = runBlocking {
        val identity = SwitchingIdentity()
        val (mirror, bookId) = seededMirror()
        val ledger = FakeLedger()
        val store = FakeStore().apply {
            beforeStamp = { ledger.recordSyncedServerMs("account-a", "ed-1", 12_000L) }
        }
        ProgressSyncController(identity, mirror, store, ledger).pushAfterSave(bookId, immediate = true)
        assertEquals(12_000L, ledger.lastSyncedServerMs("account-a", "ed-1"))
    }

    @Test
    fun `remote B between write A and acknowledgement remains eligible for next pull`() = runBlocking {
        val identity = SwitchingIdentity()
        val (mirror, bookId) = seededMirror()
        val ledger = FakeLedger()
        val b = RemoteListeningState("ed-1", 3, 900L, false, 1.5f, 12_000L)
        val cloudB = ProgressSyncCodec.toDocument("account-a", b) +
            (ProgressSyncCodec.FIELD_UPDATED_AT to b.updatedAtServerMs)
        val store = FakeStore().apply {
            beforeStamp = {
                overwriteBeforeStamp = cloudB
                cloud = mapOf(keyFor(identity) to cloudB)
                pushStamp = b.updatedAtServerMs
            }
        }
        val controller = ProgressSyncController(identity, mirror, store, ledger)
        controller.pushAfterSave(bookId, immediate = true)
        assertNull(ledger.lastSyncedServerMs("account-a", "ed-1"))
        assertEquals(10L, mirror.rows.getValue("ed-1").currentPositionSeconds)
        controller.pullBeforeResume(bookId)
        assertEquals(900L, mirror.rows.getValue("ed-1").currentPositionSeconds)
        assertEquals(12_000L, ledger.lastSyncedServerMs("account-a", "ed-1"))
    }

    @Test
    fun `account switch during pull ledger read prevents applying old account`() = runBlocking {
        val identity = SwitchingIdentity()
        val (mirror, bookId) = seededMirror()
        val backing = FakeLedger()
        val ledger = object : ProgressSyncLedger by backing {
            override fun lastSyncedServerMs(uid: String, editionId: String): Long? {
                identity.switchToB()
                return backing.lastSyncedServerMs(uid, editionId)
            }
        }
        val store = FakeStore().apply { cloud = mapOf(keyFor(identity) to newerCloudRow()) }
        ProgressSyncController(identity, mirror, store, ledger).pullBeforeResume(bookId)
        assertEquals(0, mirror.appliedCount)
        assertTrue(backing.synced.isEmpty())
    }

    @Test
    fun `account switch while recording push attempt prevents transport handoff`() = runBlocking {
        val identity = SwitchingIdentity()
        val (mirror, bookId) = seededMirror()
        val backing = FakeLedger()
        val ledger = object : ProgressSyncLedger by backing {
            override fun recordPushAttempt(uid: String, editionId: String, atMs: Long) {
                backing.recordPushAttempt(uid, editionId, atMs)
                identity.switchToB()
            }
        }
        val store = FakeStore()
        ProgressSyncController(identity, mirror, store, ledger).pushAfterSave(bookId, immediate = true)
        assertTrue(store.pushed.isEmpty())
        assertTrue(backing.synced.isEmpty())
    }

}
