package com.slukhayka.audiobooks.data.listening

import com.slukhayka.audiobooks.data.db.PlaybackProgressEntity
import com.slukhayka.audiobooks.data.identity.ListenerIdentity
import com.slukhayka.audiobooks.data.identity.LocalOnlyIdentity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * ADR-0051 (spec-43 T6) — the narrow view of the Listening State Store that
 * Progress Sync needs. [ListeningStateStore] implements it directly; tests
 * supply an in-memory fake, so the controller stays JVM-pure.
 */
interface ProgressMirror {
    /** The Edition anchor of a book's Listening State (ADR-0007), or null when unknown yet. */
    suspend fun editionIdForSync(bookId: String): String?

    /** The current row of one Edition — exactly what a resume would read. */
    suspend fun progressByEdition(editionId: String): PlaybackProgressEntity?

    /** Atomically reject a pull when a local checkpoint or sync proof changed during transport. */
    suspend fun applyRemoteProgressIfUnchanged(
        bookId: String,
        state: RemoteListeningState,
        expected: PlaybackProgressEntity?,
        canApply: () -> Boolean,
        nowMs: Long = System.currentTimeMillis()
    ): Boolean
}

/**
 * ADR-0051 (spec-43 T6) — the orchestrator of Progress Sync: pull before a
 * resume, throttled push at every save point. Every path degrades silently —
 * no Firebase config, a switched-off toggle or a failing transport leaves the
 * app exactly as it was, never an exception into playback.
 *
 * The rule set lives in [ProgressSyncPolicy]; this class only sequences it:
 *
 *  - **Pull** (`pullBeforeResume`): apply the cloud row iff strictly newer
 *    than the newest server state this device has seen; record its stamp.
 *    The round trip runs under a short budget ([PULL_BUDGET_MS]) because it
 *    sits on the critical path of a play tap: the cloud may improve WHERE a
 *    resume starts, it never decides WHEN the audio starts.
 *  - **Push** (`pushAfterSave`): honest moments (pause/completion) go at
 *    once; periodic ticks wait out the pacing window. A successful push's
 *    server stamp becomes this device's sync point.
 */
class ProgressSyncController(
    private val identity: ListenerIdentity,
    private val mirror: ProgressMirror,
    /**
     * Null without Firebase keys — then Progress Sync does not exist and
     * both entry points return immediately.
     */
    private val store: ListenerProgressSyncStore?,
    private val ledger: ProgressSyncLedger,
    private val isEnabled: () -> Boolean = { true },
    /** Wall clock, injectable for deterministic throttle tests. */
    private val nowMs: () -> Long = System::currentTimeMillis,
    /**
     * ADR-0051 — how long a resume waits for the cloud before it accepts the
     * local row. Injectable so the expiry is deterministic in tests.
     */
    private val pullBudgetMs: Long = PULL_BUDGET_MS
) {

    suspend fun pullBeforeResume(bookId: String): Unit = withContext(Dispatchers.IO) {
        if (!isEnabled()) return@withContext
        val remoteStore = store ?: return@withContext
        val editionId = mirror.editionIdForSync(bookId) ?: return@withContext

        // The round trip is bounded: this pull sits on the critical path of a
        // play tap, so a cloud that never answers — no DNS, a sleeping radio,
        // a Firestore outage — must not hold the resume hostage. Only the
        // network part spends the budget; the local write below stays outside
        // it so an expired pull can never cancel a mirror write halfway.
        val startedAtNanos = System.nanoTime()
        val result = withTimeoutOrNull(pullBudgetMs) {
            val uid = identityUid() ?: return@withTimeoutOrNull null
            if (!canSync(uid)) return@withTimeoutOrNull null
            val expectedLocal = mirror.progressByEdition(editionId)
            val remote = remoteStore.pull(uid, editionId) ?: return@withTimeoutOrNull null
            if (!canSync(uid)) return@withTimeoutOrNull null
            val syncedAtServerMs = ledger.lastSyncedServerMs(uid, editionId)
            if (!shouldApply(remote, uid, editionId, syncedAtServerMs)) {
                // A legacy millisecond mark cannot distinguish two writes in that
                // millisecond. Upgrade its proof only if the payload is already
                // reflected locally; never erase an unsynced local checkpoint.
                if (remote.revision != null && ledger.exactRevision(uid, editionId) == null &&
                    syncedAtServerMs == remote.revision.millis &&
                    sameProgress(mirror.progressByEdition(editionId), remote) && canSync(uid)
                ) recordRevisionIfNewer(uid, editionId, remote.revision)
                return@withTimeoutOrNull null
            }
            if (!canSync(uid)) return@withTimeoutOrNull null
            Triple(uid, remote, expectedLocal)
        }
        // The budget expiring and the cloud holding nothing land in the same
        // place: there is no remote row to apply and the local one stands.
        val (uid, remote, expectedLocal) = result ?: return@withContext

        if (!isEnabled()) return@withContext
        // The last identity check can suspend while a newer push is acknowledged.
        // Re-read the local watermark before applying; this adds no transport work.
        val latestSyncedAtServerMs = ledger.lastSyncedServerMs(uid, editionId)
        if (!shouldApply(remote, uid, editionId, latestSyncedAtServerMs)) return@withContext
        val previousRevision = ledger.exactRevision(uid, editionId)
        val job = kotlinx.coroutines.currentCoroutineContext()[kotlinx.coroutines.Job]
        val applied = mirror.applyRemoteProgressIfUnchanged(bookId, remote, expectedLocal, {
            isEnabled() && job?.isActive != false && remoteStore.isCurrentSession(uid) &&
                shouldApply(remote, uid, editionId, ledger.lastSyncedServerMs(uid, editionId))
        })
        if (!applied) return@withContext
        // Identity checks must share the original resume budget, including this
        // post-apply check. The local write itself is never cancelled halfway.
        val remainingMs = pullBudgetMs - (System.nanoTime() - startedAtNanos) / 1_000_000L
        if (remainingMs > 0L && withTimeoutOrNull(remainingMs) { canSync(uid) } == true) {
            val revision = remote.revision
            if (revision != null) recordRevisionIfNewer(uid, editionId, revision, previousRevision)
            else recordSyncedIfNewer(uid, editionId, remote.updatedAtServerMs)
        }
    }

    suspend fun pushAfterSave(bookId: String, immediate: Boolean): Unit =
        withContext(Dispatchers.IO) {
            if (!isEnabled()) return@withContext
            val remoteStore = store ?: return@withContext
            val uid = identityUid() ?: return@withContext
            val editionId = mirror.editionIdForSync(bookId) ?: return@withContext
            val expected = ledger.exactRevision(uid, editionId)
            val local = mirror.progressByEdition(editionId) ?: return@withContext

            if (!ProgressSyncPolicy.shouldPush(nowMs(), ledger.lastPushAttemptMs(uid, editionId), immediate)) {
                return@withContext
            }
            val payload = RemoteListeningState(
                editionId = editionId,
                chapterIndex = local.currentChapterIndex,
                positionSeconds = local.currentPositionSeconds,
                isCompleted = local.isCompleted,
                preferredSpeed = local.preferredSpeed,
                updatedAtServerMs = 0L // stamped by the server at the transport
            )
            // Recheck after local reads: the listener may have disconnected meanwhile.
            if (!canSync(uid)) return@withContext
            ledger.recordPushAttempt(uid, editionId, nowMs())
            if (!canSync(uid)) return@withContext
            val job = kotlinx.coroutines.currentCoroutineContext()[kotlinx.coroutines.Job]
            val revision = remoteStore.pushConditional(uid, payload, expected) {
                isEnabled() && job?.isActive != false
            }
            val serverStamp = revision?.millis
            if (revision != null && serverStamp != null && serverStamp > 0L && canSync(uid)) {
                recordRevisionIfNewer(uid, editionId, revision, expected)
            }
        }

    private fun shouldApply(remote: RemoteListeningState, uid: String, editionId: String, legacyMs: Long?): Boolean {
        val revision = remote.revision ?: return ProgressSyncPolicy.shouldPull(remote, legacyMs)
        val previous = ledger.exactRevision(uid, editionId)
        return if (previous == null) legacyMs == null || revision.millis > legacyMs
        else revision > previous || (revision.compareTo(previous) == 0 && revision != previous)
    }

    private fun sameProgress(local: PlaybackProgressEntity?, remote: RemoteListeningState): Boolean =
        local != null && local.currentChapterIndex == remote.chapterIndex &&
            local.currentPositionSeconds == remote.positionSeconds &&
            local.isCompleted == remote.isCompleted && local.preferredSpeed == remote.preferredSpeed

    private fun recordRevisionIfNewer(
        uid: String,
        editionId: String,
        revision: ProgressRevision,
        expectedPrevious: ProgressRevision? = null
    ) {
        synchronized(ledger) {
            val previous = ledger.exactRevision(uid, editionId)
            val legacyMs = ledger.lastSyncedServerMs(uid, editionId)
            if (previous != null) {
                // Equal timestamps with a different payload can be acknowledged
                // only while the proof read before this operation is unchanged.
                if (revision > previous || (revision.compareTo(previous) == 0 && previous == expectedPrevious)) {
                    ledger.recordExactRevision(uid, editionId, revision)
                }
            } else if (legacyMs == null || revision.millis >= legacyMs) {
                ledger.recordExactRevision(uid, editionId, revision)
            }
        }
    }

    private fun recordSyncedIfNewer(uid: String, editionId: String, serverStamp: Long) {
        synchronized(ledger) {
            val previous = ledger.lastSyncedServerMs(uid, editionId)
            if (previous == null || serverStamp > previous) {
                ledger.recordSyncedServerMs(uid, editionId, serverStamp)
            }
        }
    }

    /**
     * The listener uid to sync under, or null when there is nothing to sync:
     * a `local-…` profile has no cloud account behind it (offline bootstrap),
     * so uploading would fork the listener's identity.
     */
    private suspend fun identityUid(): String? {
        val profile = (try { identity.ensure() } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) { null }) ?: return null
        return profile.uid.takeUnless { it.startsWith(LocalOnlyIdentity.LOCAL_UID_PREFIX) }
    }

    private suspend fun canSync(uid: String): Boolean {
        if (!isEnabled()) return false
        val currentUid = try { identity.current()?.uid } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) { null }
        return isEnabled() && currentUid == uid
    }

    companion object {
        /**
         * ADR-0051 — the pull-before-resume budget. Deliberately short: the
         * cloud row may move the resume a few minutes, but the listener's
         * finger on «Грати» outranks it. A real Firestore read on a healthy
         * network lands well inside this.
         */
        const val PULL_BUDGET_MS: Long = 2_000L
    }
}
