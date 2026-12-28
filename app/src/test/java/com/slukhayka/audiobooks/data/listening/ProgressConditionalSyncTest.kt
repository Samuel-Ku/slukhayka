package com.slukhayka.audiobooks.data.listening

import com.slukhayka.audiobooks.data.db.PlaybackProgressEntity
import com.slukhayka.audiobooks.data.identity.ListenerIdentity
import com.slukhayka.audiobooks.data.identity.ListenerProfile
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

/** Controller policy over a toy transaction transport. No Firebase, Room or network. */
class ProgressConditionalSyncTest {
    private val first = ProgressRevision(9L, 100000, "fixture-first")
    private val newer = ProgressRevision(9L, 200000, "fixture-newer")

    private class Identity(var uid: String = "synthetic-A") : ListenerIdentity {
        override suspend fun ensure() = ListenerProfile(uid, "Synthetic")
        override suspend fun current() = ListenerProfile(uid, "Synthetic")
        override suspend fun setNickname(nickname: String) {}
        override suspend fun recoveryCode(): String? = null
        override suspend fun restoreFromCode(code: String): ListenerProfile? = null
    }

    private class Mirror : ProgressMirror {
        var row = PlaybackProgressEntity("ed-1", "book-1", currentPositionSeconds = 10L)
        var beforeRead: () -> Unit = {}
        var afterApply: suspend () -> Unit = {}
        override suspend fun editionIdForSync(bookId: String): String = "ed-1"
        override suspend fun progressByEdition(editionId: String): PlaybackProgressEntity {
            beforeRead()
            return row
        }
        override suspend fun applyRemoteProgressIfUnchanged(bookId: String, state: RemoteListeningState,
            expected: PlaybackProgressEntity?, canApply: () -> Boolean, nowMs: Long): Boolean {
            if (row != expected || !canApply()) return false
            row = row.copy(currentChapterIndex = state.chapterIndex, currentPositionSeconds = state.positionSeconds)
            afterApply()
            return true
        }

    }

    private class Ledger : ProgressSyncLedger {
        private val exact = mutableMapOf<Pair<String, String>, ProgressRevision>()
        private val stamps = mutableMapOf<Pair<String, String>, Long>()
        private val attempts = mutableMapOf<Pair<String, String>, Long>()
        override fun exactRevision(uid: String, editionId: String) = exact[uid to editionId]
        override fun recordExactRevision(uid: String, editionId: String, revision: ProgressRevision) {
            exact[uid to editionId] = revision
            stamps[uid to editionId] = revision.millis
        }
        override fun lastSyncedServerMs(uid: String, editionId: String) = stamps[uid to editionId]
        override fun recordSyncedServerMs(uid: String, editionId: String, serverMs: Long) { stamps[uid to editionId] = serverMs }
        override fun lastPushAttemptMs(uid: String, editionId: String) = attempts[uid to editionId]
        override fun recordPushAttempt(uid: String, editionId: String, atMs: Long) { attempts[uid to editionId] = atMs }
    }

    private class Transport : ListenerProgressSyncStore {
        val cloud = mutableMapOf<String, RemoteListeningState>()
        var online = true
        var authenticatedUid: () -> String? = { "synthetic-A" }
        override fun isCurrentSession(uid: String): Boolean = authenticatedUid() == uid
        var commits = 0
        var loseAcknowledgement = false
        var beforeCommit: suspend () -> Unit = {}
        val expected = mutableListOf<ProgressRevision?>()
        override suspend fun pull(uid: String, editionId: String) = if (online) cloud[uid] else null
        override suspend fun pushConditional(uid: String, state: RemoteListeningState,
            expected: ProgressRevision?, stillAllowed: () -> Boolean): ProgressRevision? {
            this.expected += expected
            beforeCommit()
            if (!online || authenticatedUid() != uid) return null
            val current = cloud[uid]
            val fingerprint = progressFingerprint(ProgressSyncCodec.toDocument(uid, state))
            when (conditionalProgressDecision(current != null, current?.revision, expected, fingerprint, stillAllowed())) {
                ProgressWriteDecision.REJECT -> return null
                ProgressWriteDecision.ACKNOWLEDGE -> return current?.revision
                ProgressWriteDecision.WRITE -> Unit
            }
            val revision = ProgressRevision(10L, commits + 1, fingerprint)
            cloud[uid] = state.copy(updatedAtServerMs = revision.millis, revision = revision)
            commits++
            if (loseAcknowledgement) { loseAcknowledgement = false; return null }
            return revision
        }
        override suspend fun fetchDocument(documentId: String): Map<String, Any>? = error("unexpected raw fetch")
        override suspend fun writeConditionalDocument(documentId: String, fields: Map<String, Any>,
            expected: ProgressRevision?, stillAllowed: () -> Boolean): Boolean =
            error("controller fixture must use its conditional override")

    }

    @Test
    fun `a local apply crossing the resume budget still records the exact revision`() = runBlocking {
        val identity = Identity()
        val mirror = Mirror().apply { afterApply = { delay(600L) } }
        val ledger = Ledger()
        val transport = Transport().apply { cloud[identity.uid] = state(40L, first) }
        val controller = ProgressSyncController(identity, mirror, transport, ledger, pullBudgetMs = 500L)
        controller.pullBeforeResume("book-1")
        assertEquals(40L, mirror.row.currentPositionSeconds)
        assertEquals(first, ledger.exactRevision(identity.uid, "ed-1"))
        mirror.row = mirror.row.copy(currentPositionSeconds = 55L)
        controller.pushAfterSave("book-1", immediate = true)
        assertEquals(55L, transport.cloud.getValue(identity.uid).positionSeconds)
    }

    private fun state(position: Long, revision: ProgressRevision) =
        RemoteListeningState("ed-1", 0, position, false, 1f, revision.millis, revision = revision)

    @Test
    fun `missing exact baseline never authorizes replacing an existing different state`() {
        assertEquals(ProgressWriteDecision.REJECT,
            conditionalProgressDecision(true, first, null, "different-payload", true))
        assertEquals(ProgressWriteDecision.WRITE,
            conditionalProgressDecision(false, null, null, "new-payload", true))
    }

    @Test
    fun `same millisecond update during local read cannot lend a newer baseline to stale position`() = runBlocking {
        assertEquals(first.millis, newer.millis)
        val identity = Identity()
        val ledger = Ledger().apply { recordExactRevision(identity.uid, "ed-1", first) }
        val mirror = Mirror()
        val transport = Transport().apply { cloud[identity.uid] = state(100L, first) }
        mirror.beforeRead = {
            transport.cloud[identity.uid] = state(200L, newer)
            ledger.recordExactRevision(identity.uid, "ed-1", newer)
        }
        ProgressSyncController(identity, mirror, transport, ledger).pushAfterSave("book-1", immediate = true)
        assertEquals(0, transport.commits)
        assertEquals(200L, transport.cloud.getValue(identity.uid).positionSeconds)
        assertEquals(newer, transport.cloud.getValue(identity.uid).revision)
        assertTrue("push baseline must precede the local snapshot", transport.expected.all { it == first })
    }

    @Test
    fun `legitimate backward seek writes when exact baseline is unchanged`() = runBlocking {
        val identity = Identity()
        val ledger = Ledger().apply { recordExactRevision(identity.uid, "ed-1", first) }
        val mirror = Mirror().apply { row = row.copy(currentPositionSeconds = 3L) }
        val transport = Transport().apply { cloud[identity.uid] = state(100L, first) }
        ProgressSyncController(identity, mirror, transport, ledger).pushAfterSave("book-1", immediate = true)
        assertEquals(1, transport.commits)
        assertEquals(3L, transport.cloud.getValue(identity.uid).positionSeconds)
    }

    @Test
    fun `offline failure keeps exact baseline available for a later explicit retry`() = runBlocking {
        val identity = Identity()
        val ledger = Ledger().apply { recordExactRevision(identity.uid, "ed-1", first) }
        val transport = Transport().apply { cloud[identity.uid] = state(100L, first); online = false }
        val controller = ProgressSyncController(identity, Mirror(), transport, ledger)
        controller.pushAfterSave("book-1", immediate = true)
        assertEquals(0, transport.commits)
        assertEquals(first, ledger.exactRevision(identity.uid, "ed-1"))
        transport.online = true
        controller.pushAfterSave("book-1", immediate = true)
        assertEquals(1, transport.commits)
        assertEquals(10L, transport.cloud.getValue(identity.uid).positionSeconds)
    }

    @Test
    fun `lost acknowledgement retries identical state without a second write`() = runBlocking {
        val identity = Identity()
        val ledger = Ledger().apply { recordExactRevision(identity.uid, "ed-1", first) }
        val transport = Transport().apply {
            cloud[identity.uid] = state(100L, first)
            loseAcknowledgement = true
        }
        val controller = ProgressSyncController(identity, Mirror(), transport, ledger)
        controller.pushAfterSave("book-1", immediate = true)
        assertEquals(1, transport.commits)
        controller.pushAfterSave("book-1", immediate = true)
        assertEquals(1, transport.commits)
        assertEquals(10L, transport.cloud.getValue(identity.uid).positionSeconds)
        assertEquals(transport.cloud.getValue(identity.uid).revision, ledger.exactRevision(identity.uid, "ed-1"))
    }

    @Test
    fun `legacy equal millisecond proof cannot roll back a later local checkpoint`() = runBlocking {
        val identity = Identity()
        val ledger = Ledger().apply { recordSyncedServerMs(identity.uid, "ed-1", first.millis) }
        val mirror = Mirror().apply { row = row.copy(currentPositionSeconds = 120L) }
        val transport = Transport().apply { cloud[identity.uid] = state(100L, first) }
        val controller = ProgressSyncController(identity, mirror, transport, ledger)
        controller.pullBeforeResume("book-1")
        assertEquals(120L, mirror.row.currentPositionSeconds)
        assertNull(ledger.exactRevision(identity.uid, "ed-1"))
        controller.pushAfterSave("book-1", immediate = true)
        assertEquals(0, transport.commits)
        assertEquals(100L, transport.cloud.getValue(identity.uid).positionSeconds)
    }

    @Test
    fun `legacy matching checkpoint upgrades proof then permits a legitimate rewind`() = runBlocking {
        val identity = Identity()
        val ledger = Ledger().apply { recordSyncedServerMs(identity.uid, "ed-1", first.millis) }
        val mirror = Mirror()
        val transport = Transport().apply { cloud[identity.uid] = state(10L, first).copy(preferredSpeed = null) }
        val controller = ProgressSyncController(identity, mirror, transport, ledger)
        controller.pullBeforeResume("book-1")
        assertEquals(first, ledger.exactRevision(identity.uid, "ed-1"))
        mirror.row = mirror.row.copy(currentPositionSeconds = 3L)
        controller.pushAfterSave("book-1", immediate = true)
        assertEquals(1, transport.commits)
        assertEquals(3L, transport.cloud.getValue(identity.uid).positionSeconds)
    }

    @Test
    fun `opt out account switch and cancellation prevent suspended toy transaction commit`() = runBlocking {
        for (action in listOf("opt-out", "switch", "cancel")) {
            val identity = Identity()
            val ledger = Ledger().apply { recordExactRevision(identity.uid, "ed-1", first) }
            val enabled = java.util.concurrent.atomic.AtomicBoolean(true)
            val entered = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val transport = Transport().apply {
                cloud["synthetic-A"] = state(100L, first)
                cloud["synthetic-B"] = state(300L, newer)
                authenticatedUid = { identity.uid }
                beforeCommit = { entered.complete(Unit); release.await() }
            }
            val before = transport.cloud.toMap()
            val controller = ProgressSyncController(identity, Mirror(), transport, ledger, isEnabled = { enabled.get() })
            val push = async { controller.pushAfterSave("book-1", immediate = true) }
            entered.await()
            when (action) {
                "opt-out" -> enabled.set(false)
                "switch" -> identity.uid = "synthetic-B"
                "cancel" -> push.cancelAndJoin()
            }
            release.complete(Unit)
            if (action != "cancel") push.await()
            assertEquals(action, 0, transport.commits)
            assertEquals(action, before, transport.cloud)
            assertNull(ledger.exactRevision("synthetic-B", "ed-1"))
        }
    }
}
