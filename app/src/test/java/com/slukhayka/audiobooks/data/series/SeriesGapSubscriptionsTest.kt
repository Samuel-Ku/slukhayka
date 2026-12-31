package com.slukhayka.audiobooks.data.series

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.slukhayka.audiobooks.data.db.AudiobookDatabase
import com.slukhayka.audiobooks.data.db.WorkEntity
import com.slukhayka.audiobooks.data.db.WorkSourceEntity
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = android.app.Application::class)
class SeriesGapSubscriptionsTest {
    private lateinit var context: Context
    private lateinit var db: AudiobookDatabase
    private val dao get() = db.audiobookDao()
    private val title = "Цикл «Обрій»"
    private fun store() = SeriesGapSubscriptions(context, dao)

    @Before fun before() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AudiobookDatabase::class.java).allowMainThreadQueries().build()
        store().clear()
    }
    @After fun after() { store().clear(); db.close() }

    private suspend fun part(number: Int?, id: String = "work-$number", series: String = title) {
        dao.upsertWorkWithSource(
            WorkEntity(id, id, "Частина $number", "Автор", seriesTitle = series, seriesIndex = number),
            WorkSourceEntity("source-$id", id, "sluhayua", "https://sluhay.com.ua/$id"),
        )
    }

    @Test fun `arrival without explicit subscription emits nothing`() = runBlocking {
        part(1); part(3)
        assertFalse(store().isSubscribed(title))
        part(2)
        assertTrue(store().reconcile().isEmpty())
        assertTrue(store().pendingArrivals().isEmpty())
    }

    @Test fun `opt in survives reopening and gap arrival queues exactly once across retries and acknowledgement`() = runBlocking {
        part(1); part(3)
        assertTrue(store().subscribe(title))
        assertTrue(store().subscribe(title))
        assertTrue(store().isSubscribed(title))
        part(2)
        val event = store().reconcile().single()
        assertEquals(title, event.seriesTitle)
        assertEquals(2, event.part)
        assertEquals("work-2", event.workId)
        assertEquals(listOf(event), store().pendingArrivals())
        assertTrue("restart/repeated snapshot cannot queue the arrival again", store().reconcile().isEmpty())
        store().acknowledge(event.id)
        assertTrue(store().pendingArrivals().isEmpty())
        assertTrue("acknowledging is not re-arming", store().reconcile().isEmpty())
    }

    @Test fun `two concurrent scanners queue one durable event`() = runBlocking {
        part(1); part(3)
        assertTrue(store().subscribe(title))
        part(2)
        val results = coroutineScope { List(2) { async { store().reconcile() } }.awaitAll() }
        assertEquals(1, results.sumOf { it.size })
        assertEquals(1, store().pendingArrivals().size)
    }

    @Test fun `withdrawal and local cleanup prevent arrivals and remove pending events`() = runBlocking {
        part(1); part(3)
        store().subscribe(title)
        store().unsubscribe(title)
        part(2)
        assertTrue(store().reconcile().isEmpty())
        assertFalse(store().isSubscribed(title))
        part(5)
        store().subscribe(title) // Now missing only 4.
        part(4)
        assertEquals(4, store().reconcile().single().part)
        store().unsubscribe(title)
        assertTrue(store().pendingArrivals().isEmpty())
        store().subscribe(title)
        store().clear()
        assertFalse(store().isSubscribed(title))
        assertTrue(store().pendingArrivals().isEmpty())
    }

    @Test fun `multiple sources of one Work do not duplicate but conflicting Works do not prove an arrival`() = runBlocking {
        part(1); part(3)
        store().subscribe(title)
        part(2)
        part(2, id = "another-work-2")
        assertTrue(store().reconcile().isEmpty())
        // A metadata correction removes the conflicting numeric claim.
        part(null, id = "another-work-2")
        dao.upsertWorkSource(WorkSourceEntity("second-source", "work-2", "soundbooks", "https://sound-books.net/2"))
        assertEquals("work-2", store().reconcile().single().workId)
        assertTrue(store().reconcile().isEmpty())
    }

    @Test fun `unknown numbering and another series do not close a watched gap`() = runBlocking {
        part(1); part(3)
        store().subscribe(title)
        part(null)
        part(2, id = "other-cycle", series = "Інша серія")
        assertTrue(store().reconcile().isEmpty())
        assertTrue(store().pendingArrivals().isEmpty())
    }

    @Test fun `very wide gap is retained as ranges and one known part creates one event`() = runBlocking {
        part(1); part(Int.MAX_VALUE)
        assertTrue(store().subscribe(title))
        part(2)
        assertEquals(2, store().reconcile().single().part)
        assertTrue(store().reconcile().isEmpty())
    }

    @Test fun `temporary empty catalog does not erase the watched gap`() = runBlocking {
        part(1); part(3)
        store().subscribe(title)
        db.openHelper.writableDatabase.execSQL("DELETE FROM work_sources")
        assertTrue(store().reconcile().isEmpty())
        assertTrue(store().isSubscribed(title))
        part(1); part(3)
        assertTrue(store().reconcile().isEmpty())
        part(2)
        assertEquals(2, store().reconcile().single().part)
    }

    @Test fun `already complete numbering has no missing-part subscription to invent`() = runBlocking {
        part(1); part(2); part(3)
        assertFalse(store().subscribe(title))
        assertFalse(store().isSubscribed(title))
    }
}
