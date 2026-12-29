package com.slukhayka.audiobooks.data.collective

import android.app.Application
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.withTransaction
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.slukhayka.audiobooks.data.db.AudiobookDatabase
import com.slukhayka.audiobooks.data.db.FeedSnapshotEntity
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.asContextElement
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Real SQLite delegation observes actual mapped rows and pauses before the real write lock. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class RoomCollectiveAttemptAtomicityTest {

    private val a = CollectiveFeedBlock(
        blockKey = "sluhayua|RECOMMENDATIONS", sourceId = "sluhayua",
        kind = CollectiveBlockKind.RECOMMENDATIONS, name = "До «Тарас Бульба»",
        provenanceUrl = "https://sluhay.com.ua/2932269:Микола-Гоголь-Тарас-Бульба",
        cards = listOf(
                CollectiveBlockCard("sluhayua", "https://sluhay.com.ua/7043213:Кониський-Олександр-Семен-Жук-і-його-родичі", "Семен Жук і його родичі", "Кониський Олександр", "https://fixture.invalid/covers/a.png")
        ), fetchedAt = 1000L, staleAfter = 86401000L, version = 1L,
        lastAttempt = CollectiveAttempt(1000L, CollectiveAttemptStatus.SUCCESS)
    )

    private val b = CollectiveFeedBlock(
        blockKey = "sluhayua|RECOMMENDATIONS", sourceId = "sluhayua",
        kind = CollectiveBlockKind.RECOMMENDATIONS, name = "До «Сердешна Оксана»",
        provenanceUrl = "https://sluhay.com.ua/5931576:grigorij-kvitka-osnovjanenko-serdjeshna-oksana",
        cards = listOf(
                CollectiveBlockCard("sluhayua", "https://sluhay.com.ua/2932269:Микола-Гоголь-Тарас-Бульба", "Тарас Бульба", "Микола Гоголь", "https://fixture.invalid/covers/b.png"),
                CollectiveBlockCard("sluhayua", "https://sluhay.com.ua/7043213:Кониський-Олександр-Семен-Жук-і-його-родичі", "Семен Жук і його родичі", "Кониський Олександр", "https://fixture.invalid/covers/a.png")
        ), fetchedAt = 2000L, staleAfter = 86402000L, version = 2L,
        lastAttempt = CollectiveAttempt(2000L, CollectiveAttemptStatus.SUCCESS)
    )

    private val attempt = CollectiveAttempt(3000L, CollectiveAttemptStatus.TIMEOUT)

    @Test(timeout = 90_000L)
    fun `recording an attempt preserves a complete block committed before its write transaction`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val name = "collective-attempt-${UUID.randomUUID()}.db"
        val gate = AttemptBoundary()
        var owner: AudiobookDatabase? = null
        var peer: AudiobookDatabase? = null
        var ownerExecutor: ExecutorService? = null
        var peerExecutor: ExecutorService? = null
        var recording: Job? = null
        var bodyFailure: Throwable? = null
        try {
            withTimeout(60_000L) {
                assertEquals(Application::class.java, context.javaClass)
                ownerExecutor = Executors.newSingleThreadExecutor()
                peerExecutor = Executors.newSingleThreadExecutor()
                owner = Room.databaseBuilder(context, AudiobookDatabase::class.java, name)
                    .setJournalMode(RoomDatabase.JournalMode.WRITE_AHEAD_LOGGING)
                    .setQueryExecutor(requireNotNull(ownerExecutor))
                    .setTransactionExecutor(requireNotNull(ownerExecutor))
                    .openHelperFactory(ObservedOpenHelperFactory(gate))
                    .build()
                peer = Room.databaseBuilder(context, AudiobookDatabase::class.java, name)
                    .setJournalMode(RoomDatabase.JournalMode.WRITE_AHEAD_LOGGING)
                    .setQueryExecutor(requireNotNull(peerExecutor))
                    .setTransactionExecutor(requireNotNull(peerExecutor))
                    .build()
                val ownerDb = requireNotNull(owner)
                val peerDb = requireNotNull(peer)
                val ownerStore = RoomCollectiveFeedBlockStore(ownerDb.audiobookDao())
                val peerStore = RoomCollectiveFeedBlockStore(peerDb.audiobookDao())
                val rowB = row(b)
                assertTrue(peerStore.activate(a))
                assertEquals(a, ownerStore.active(a.blockKey))
                assertEquals(58, ownerDb.openHelper.writableDatabase.version)
                assertEquals(58, peerDb.openHelper.writableDatabase.version)
                assertEquals(context.getDatabasePath(name).canonicalFile, java.io.File(ownerDb.openHelper.writableDatabase.path).canonicalFile)
                assertEquals(context.getDatabasePath(name).canonicalFile, java.io.File(peerDb.openHelper.writableDatabase.path).canonicalFile)

                recording = launch(Dispatchers.Default + gate.marker.asContextElement(true)) {
                    ownerStore.recordAttempt(a.blockKey, attempt)
                }
                assertFalse("owner has not entered SQLite", withTimeout(10_000L) { gate.arrived.await() })

                // The owner's real BEGIN has not entered SQLite. A second real Room connection
                // can commit B even when a corrected implementation begins before its first read.
                withTimeout(10_000L) { assertTrue(peerStore.activate(b)) }
                assertEquals(b, peerStore.active(b.blockKey))
                assertEquals(rowB, peerDb.audiobookDao().getFeedSnapshot("sluhayua", "collective-recommendations"))
                gate.release.countDown()
                withTimeout(10_000L) { requireNotNull(recording).join() }
                assertTrue(requireNotNull(recording).isCompleted)
                assertFalse(requireNotNull(recording).isCancelled)
                assertEquals("S2_ROOM_ATTEMPT_PRESERVATION_FIRST: recording a failure must preserve the newly committed complete block",
                    b.copy(lastAttempt = attempt), ownerStore.active(a.blockKey))
                assertEquals(b.copy(lastAttempt = attempt), peerStore.active(a.blockKey))
                assertEquals(listOf(row(b.copy(lastAttempt = attempt))),
                    peerDb.audiobookDao().getFeedSnapshots("sluhayua", "collective-recommendations"))

                // A failed outer transaction must not publish the attempted update.
                class Rollback : RuntimeException()
                try {
                    ownerDb.withTransaction {
                        val dao = ownerDb.audiobookDao()
                        dao.recordCollectiveFeedAttempt(b.sourceId, rowB.feedKey, b.lastAttempt)
                        assertEquals(rowB, dao.getFeedSnapshot(b.sourceId, rowB.feedKey))
                        throw Rollback()
                    }
                } catch (_: Rollback) {
                    // Verify the rollback through both connections below.
                }
                assertEquals(b.copy(lastAttempt = attempt), ownerStore.active(b.blockKey))
                assertEquals(b.copy(lastAttempt = attempt), peerStore.active(b.blockKey))
            }
        } catch (failure: Throwable) {
            bodyFailure = failure
            throw failure
        } finally {
            // Always release the owned real SQL call before cancellation/close. Every cleanup
            // is independent; primary failure is retained and later errors remain suppressed.
            gate.release.countDown()
            var cleanupFailure: Throwable? = null
            suspend fun cleanup(action: suspend () -> Unit) {
                try { action() } catch (failure: Throwable) {
                    val primary = bodyFailure ?: cleanupFailure
                    if (primary == null) cleanupFailure = failure else primary.addSuppressed(failure)
                }
            }
            withContext(NonCancellable) {
                cleanup { withTimeout(15_000L) { recording?.cancelAndJoin() } }
                cleanup { withContext(Dispatchers.IO) { owner?.close() } }
                cleanup { withContext(Dispatchers.IO) { peer?.close() } }
                cleanup { ownerExecutor?.shutdownNow() }
                cleanup { peerExecutor?.shutdownNow() }
                cleanup { withContext(Dispatchers.IO) { ownerExecutor?.let { assertTrue(it.awaitTermination(5, TimeUnit.SECONDS)) } } }
                cleanup { withContext(Dispatchers.IO) { peerExecutor?.let { assertTrue(it.awaitTermination(5, TimeUnit.SECONDS)) } } }
                cleanup { assertTrue(context.deleteDatabase(name)) }
            }
            if (bodyFailure == null) cleanupFailure?.let { throw it }
        }
    }

    private fun row(block: CollectiveFeedBlock) = FeedSnapshotEntity(
        sourceId = block.sourceId, feedKey = collectiveFeedKey(block.kind), pageCursor = "",
        fetchedAt = block.fetchedAt, cardsJson = CollectiveFeedBlockCodec.encode(block)
    )

    private class AttemptBoundary {
        val marker = ThreadLocal<Boolean>()
        val arrived = CompletableDeferred<Boolean>()
        val release = CountDownLatch(1)
        fun beforeBegin(database: SupportSQLiteDatabase) {
            if (marker.get() == true && arrived.complete(database.inTransaction())) {
                check(release.await(15, TimeUnit.SECONDS)) { "Owned SQL boundary release timed out" }
            }
        }
    }

    private class ObservedOpenHelperFactory(private val gate: AttemptBoundary) : SupportSQLiteOpenHelper.Factory {
        override fun create(configuration: SupportSQLiteOpenHelper.Configuration): SupportSQLiteOpenHelper {
            val helper = FrameworkSQLiteOpenHelperFactory().create(configuration)
            return object : SupportSQLiteOpenHelper by helper {
                override val writableDatabase: SupportSQLiteDatabase get() = wrap(helper.writableDatabase)
                override val readableDatabase: SupportSQLiteDatabase get() = wrap(helper.readableDatabase)
            }
        }

        private fun wrap(database: SupportSQLiteDatabase): SupportSQLiteDatabase = object : SupportSQLiteDatabase by database {
            override fun beginTransaction() {
                gate.beforeBegin(database)
                database.beginTransaction()
            }

            override fun beginTransactionNonExclusive() {
                gate.beforeBegin(database)
                database.beginTransactionNonExclusive()
            }
        }
    }
}
