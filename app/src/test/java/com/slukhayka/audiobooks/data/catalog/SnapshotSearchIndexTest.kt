package com.slukhayka.audiobooks.data.catalog

import android.content.Context
import androidx.room.Room
import androidx.room.withTransaction
import androidx.test.core.app.ApplicationProvider
import com.slukhayka.audiobooks.data.db.AudiobookDatabase
import com.slukhayka.audiobooks.data.imports.LibraryImport
import com.slukhayka.audiobooks.data.merge.MergeKey
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executor
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = android.app.Application::class)
class SnapshotSearchIndexTest {
    @Test
    fun `snapshot removes stale duplicates and keeps last write order across replay`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val statements = CopyOnWriteArrayList<String>()
        val db = Room.inMemoryDatabaseBuilder(context, AudiobookDatabase::class.java)
            .setQueryCallback({ sql, _ -> statements += sql }, Executor { it.run() }).build()
        try {
            val dao = db.audiobookDao()
            val catalog = SourceCatalog(dao, emptyList(), LibraryImport(dao, context, emptyList()),
                writeBatchRunner = { block -> db.withTransaction { block() } })
            val one = MergeKey.keyFor("One", "Author")
            val two = MergeKey.keyFor("Two", "Author")
            val three = MergeKey.keyFor("Three", "Author")
            repeat(2) { dao.insertWorkSearchRow(two, "stale", "", "", "") }
            dao.insertWorkSearchRow("other", "untouched", "author", "", "")
            val rows = sequenceOf(
                "librivox\thttps://archive.org/details/one\ten\t100\tOne\tAuthor",
                "librivox\thttps://archive.org/details/two\ten\t100\tTwo\tAuthor",
                "librivox\thttps://archive.org/details/three\ten\t100\tThree\tAuthor",
                "librivox\thttps://archive.org/details/another\ten\t100\tOne\tAuthor"
            )
            repeat(2) { pass ->
                statements.clear()
                catalog.importSnapshot(rows, 0) { assertEquals(4, it) }
                assertEquals(4, dao.workSearchRowCount())
                assertEquals(listOf("other", two, three, one), dao.matchWorkSearch("author", 10))
                assertEquals(2, dao.getWorkSourcesForWorkSync(one).size)
                // First pass only replaces the stale Two and repeated One.
                // All four writes on replay replace existing rows without a batch scan.
                assertEquals(if (pass == 0) 2 else 4, statements.count { it.startsWith("DELETE FROM works_fts") })
                assertEquals(if (pass == 0) 1 else 0, statements.count { "FROM works_fts WHERE workId IN" in it })
            }
        } finally {
            db.close()
        }
    }
}
