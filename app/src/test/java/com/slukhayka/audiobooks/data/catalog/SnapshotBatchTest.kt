package com.slukhayka.audiobooks.data.catalog

import android.content.Context
import androidx.room.Room
import androidx.room.withTransaction
import androidx.test.core.app.ApplicationProvider
import com.slukhayka.audiobooks.data.db.AudiobookDao
import com.slukhayka.audiobooks.data.db.AudiobookDatabase
import com.slukhayka.audiobooks.data.db.WorkEntity
import com.slukhayka.audiobooks.data.db.WorkSourceEntity
import com.slukhayka.audiobooks.data.imports.LibraryImport
import com.slukhayka.audiobooks.data.merge.MergeKey
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SnapshotBatchTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private fun url(path: String) = "https://archive.org/details/$path"
    private fun row(path: String, title: String) = "librivox\t${url(path)}\ten\t100\t$title\tAuthor"
    private fun key(title: String) = MergeKey.keyFor(title, "Author")

    private fun catalogFor(
        db: AudiobookDatabase,
        dao: AudiobookDao = db.audiobookDao(),
        beforeCommit: suspend () -> Unit = {}
    ) = SourceCatalog(
        dao, emptyList(), LibraryImport(dao, context, emptyList()),
        writeBatchRunner = { block ->
            db.withTransaction {
                block()
                beforeCommit()
            }
        }
    )

    private fun withCatalog(test: suspend (AudiobookDatabase, SourceCatalog) -> Unit) = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(context, AudiobookDatabase::class.java).build()
        try {
            test(db, catalogFor(db))
        } finally {
            db.close()
        }
    }

    @Test
    fun `a volume reconciles a later id after the batch lookup without duplicating either work`() =
        withCatalog { db, catalog ->
            val dao = db.audiobookDao()
            val volume = catalog.writeWorkEdition("librivox", "Saga: One", "Author", "",
                url("original"), seriesTitle = "Saga").work
            assertEquals(key("Saga One"), volume.id)
            catalog.importSnapshot(sequenceOf(row("keep", "Saga"), row("shared", "Saga")), 0) {}
            val legacy = key("Saga")
            // The shared URL repairs this missing row before the later Saga card arrives.
            dao.deleteWorkSearchRows(legacy)
            val rows = sequenceOf(row("new", "New"), row("shared", "Saga One"),
                row("later", "Saga"), row("again", "New"))
            catalog.importSnapshot(rows, 0) { assertEquals(4, it) }
            assertEquals(setOf(url("keep"), url("later")),
                dao.getWorkSourcesForWorkSync(legacy).map { it.sourceUrl }.toSet())
            assertEquals(setOf(url("original"), url("shared")),
                dao.getWorkSourcesForWorkSync(volume.id).map { it.sourceUrl }.toSet())
            assertEquals(listOf(volume.id, legacy, key("New")), dao.matchWorkSearch("author", 10))
            assertEquals(3, dao.workSearchRowCount())
        }

    @Test
    fun `failure and cancellation before commit restore stale rows and leave the checkpoint untouched`() =
        withCatalog { db, healthy ->
            val dao = db.audiobookDao()
            val id = key("Old")
            repeat(2) { dao.insertWorkSearchRow(id, "stale", "", "", "") }
            val rows = sequenceOf(row("new", "New"), row("old", "Old"), row("again", "New"))
            var checkpoint = 0
            for (stop in listOf(IllegalStateException("failed"), CancellationException("cancelled"))) {
                val interrupted = catalogFor(db) {
                    assertEquals(listOf(id, key("New")), dao.matchWorkSearch("author", 10))
                    throw stop
                }
                val failure = runCatching {
                    interrupted.importSnapshot(rows, checkpoint) { checkpoint = it }
                }.exceptionOrNull()
                assertEquals(stop.javaClass, failure?.javaClass)
                assertEquals(stop.message, failure?.message)
                assertEquals(0, checkpoint)
                assertEquals(0, dao.countWorks())
                assertEquals(0, dao.countWorkSources())
                assertEquals(listOf(id, id), dao.matchWorkSearch("stale", 10))
                assertEquals(2, dao.workSearchRowCount())
            }
            healthy.importSnapshot(rows, checkpoint) { checkpoint = it }
            assertEquals(3, checkpoint)
            assertEquals(2, dao.workSearchRowCount())
            assertEquals(listOf(id, key("New")), dao.matchWorkSearch("author", 10))
        }

    @Test
    fun `cancelling the importing job after its first insertion rolls back the open page`() =
        withCatalog { db, healthy ->
            val dao = db.audiobookDao()
            var writes = 0
            val cancelling = object : AudiobookDao by dao {
                override suspend fun upsertUnindexedSnapshotWork(work: WorkEntity, workSource: WorkSourceEntity) {
                    dao.upsertUnindexedSnapshotWork(work, workSource)
                    writes++
                    currentCoroutineContext().cancel()
                }
            }
            val catalog = catalogFor(db, cancelling)
            val rows = sequenceOf(row("one", "One"), row("two", "Two"))
            var checkpoint = 0
            coroutineScope {
                val job = launch { catalog.importSnapshot(rows, 0) { checkpoint = it } }
                job.join()
                assertTrue(job.isCancelled)
            }
            assertEquals(1, writes)
            assertEquals(0, checkpoint)
            assertEquals(0, dao.countWorks())
            assertEquals(0, dao.countWorkSources())
            assertEquals(0, dao.workSearchRowCount())
            healthy.importSnapshot(rows, checkpoint) { checkpoint = it }
            assertEquals(2, checkpoint)
            assertEquals(listOf(key("One"), key("Two")), dao.matchWorkSearch("author", 10))
        }

    @Test
    fun `repeated id survives cancellation between pages and replay from a lost checkpoint`() =
        withCatalog { db, catalog ->
            val dao = db.audiobookDao()
            val rows = (1..101).asSequence().map { row("book$it", if (it == 101) "Book 1" else "Book $it") }
            val stop = CancellationException("after commit")
            var checkpoint = 0
            val failure = runCatching {
                catalog.importSnapshot(rows, 0) {
                    checkpoint = it
                    throw stop
                }
            }.exceptionOrNull()
            assertEquals(stop.javaClass, failure?.javaClass)
            assertEquals(stop.message, failure?.message)
            assertEquals(100, checkpoint)
            assertEquals(100, dao.workSearchRowCount())
            for (start in listOf(checkpoint, 0)) {
                catalog.importSnapshot(rows, start) { checkpoint = it }
                assertEquals(101, checkpoint)
                assertEquals(101, dao.countWorkSources())
                assertEquals(100, dao.workSearchRowCount())
                assertEquals((2..100).map { key("Book $it") } + key("Book 1"),
                    dao.matchWorkSearch("author", 110))
            }
        }
}
