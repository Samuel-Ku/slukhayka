package com.slukhayka.audiobooks.data.series

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.slukhayka.audiobooks.data.db.AudiobookDao
import com.slukhayka.audiobooks.data.db.AudiobookDatabase
import com.slukhayka.audiobooks.data.db.EditionEntity
import com.slukhayka.audiobooks.data.db.WorkEntity
import com.slukhayka.audiobooks.data.db.WorkSourceEntity
import kotlinx.coroutines.CompletableDeferred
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
@Config(sdk = [36])
class SeriesNarratorSubscriptionsTest {
    private lateinit var context: Context
    private lateinit var db: AudiobookDatabase
    private val dao get() = db.audiobookDao()
    private val title = "Цикл спостерігачів"
    private fun store() = SeriesGapSubscriptions(context, dao)

    @Before fun before() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AudiobookDatabase::class.java).allowMainThreadQueries().build()
        store().clear()
    }
    @After fun after() { store().clear(); db.close() }

    private suspend fun work(id: String = "work-one", number: Int = 1, series: String = title) {
        dao.upsertWorkWithSource(
            WorkEntity(id, id, "Книжка $id", "Орися Лугова", seriesTitle = series, seriesIndex = number),
            WorkSourceEntity("source-$id", id, "sluhayua", "https://sluhay.com.ua/$id"))
    }

    private suspend fun voice(name: String, workId: String = "work-one", id: String = "edition-$workId-$name") {
        dao.insertEdition(EditionEntity(id = id, workId = workId, language = "uk", narrator = name, addedAt = 1L))
    }

    @Test fun `gap opt in never grants narrator consent and complete series can watch voices independently`() = runBlocking {
        work(); voice("Марта Осіння")
        assertFalse(store().subscribe(title))
        assertTrue(store().subscribeNarrators(title))
        assertTrue(store().isNarratorSubscribed(title))
        assertFalse(store().isSubscribed(title))
        work("work-three", 3)
        assertTrue(store().subscribe(title))
        store().unsubscribeNarrators(title)
        voice("Остап Верес")
        store().reconcile()
        assertTrue(store().pendingNarratorArrivals().isEmpty())
        assertTrue(store().isSubscribed(title))
        assertFalse(store().isNarratorSubscribed(title))
        work("work-two", 2)
        assertEquals(2, store().reconcile().single().part)
    }

    @Test fun `historical voices are baseline and new voice survives reopening acknowledgement and repeat scans`() = runBlocking {
        work(); voice("Марта Осіння"); voice("Остап Верес")
        assertTrue(store().subscribeNarrators(title))
        assertTrue(store().subscribeNarrators(title))
        assertTrue(store().reconcile().isEmpty())
        assertTrue(store().pendingNarratorArrivals().isEmpty())
        voice("Данило Степовий")
        store().reconcile()
        val event = store().pendingNarratorArrivals().single()
        assertEquals(title, event.seriesTitle)
        assertEquals("work-one", event.workId)
        assertEquals("Данило Степовий", event.narrator)
        assertEquals(listOf(event), store().pendingNarratorArrivals())
        store().reconcile()
        assertEquals(listOf(event), store().pendingNarratorArrivals())
        store().acknowledgeNarrator(event.id)
        assertTrue(store().pendingNarratorArrivals().isEmpty())
        db.openHelper.writableDatabase.execSQL("DELETE FROM editions WHERE narrator = ?", arrayOf("Данило Степовий"))
        store().reconcile()
        voice("Данило Степовий", id = "duplicate-source-rendition")
        store().reconcile()
        assertTrue("acknowledgement never re-arms a voice", store().pendingNarratorArrivals().isEmpty())
        assertEquals(0, dao.countLibraryEntries())
        assertTrue("a local metadata event does not import audio", dao.getAllAudiobooksOnce().isEmpty())
    }

    @Test fun `normalized aliases and unknown source placeholders cannot invent a new voice`() = runBlocking {
        work(); voice("Марта Осіння")
        store().subscribeNarrators(title)
        for (name in listOf("МАРТА ОСІННЯ", "  Марта Осіння  ", "", "   ", "YouTube", "4read Voice Narrator", "soundbooks narrator")) voice(name)
        store().reconcile()
        assertTrue(store().pendingNarratorArrivals().isEmpty())
        voice("Остап Верес")
        store().reconcile()
        assertEquals(listOf("Остап Верес"), store().pendingNarratorArrivals().map { it.narrator })
    }

    @Test fun `newly encountered work is baselined silently while a known work can acquire its first known voice`() = runBlocking {
        work()
        store().subscribeNarrators(title)
        work("new-work", 2); voice("Ірина Берегова", "new-work")
        work("other-series", 1, "Інший цикл"); voice("Тарас Лісовий", "other-series")
        store().reconcile()
        assertTrue(store().pendingNarratorArrivals().isEmpty())
        voice("Марта Осіння")
        store().reconcile()
        val event = store().pendingNarratorArrivals().single()
        assertEquals("work-one", event.workId)
        assertEquals("Марта Осіння", event.narrator)
        store().acknowledgeNarrator(event.id)
        voice("Данило Степовий", "new-work")
        store().reconcile()
        assertEquals(listOf("new-work"), store().pendingNarratorArrivals().map { it.workId })
    }

    @Test fun `withdrawal clears voice events only and a later opt in takes a fresh baseline`() = runBlocking {
        work(); work("work-three", 3); voice("Марта Осіння")
        store().subscribe(title); store().subscribeNarrators(title)
        voice("Остап Верес"); work("work-two", 2)
        store().reconcile()
        val part = store().pendingArrivals().single()
        assertEquals(1, store().pendingNarratorArrivals().size)
        store().unsubscribeNarrators(title)
        assertTrue(store().pendingNarratorArrivals().isEmpty())
        assertEquals(listOf(part), store().pendingArrivals())
        assertTrue(store().subscribeNarrators(title))
        store().reconcile()
        assertTrue(store().pendingNarratorArrivals().isEmpty())
        store().unsubscribe(title)
        assertTrue(store().isNarratorSubscribed(title))
        voice("Данило Степовий")
        store().reconcile()
        assertEquals(listOf("Данило Степовий"), store().pendingNarratorArrivals().map { it.narrator })
        store().clear()
        assertFalse(store().isNarratorSubscribed(title))
        assertTrue(store().pendingNarratorArrivals().isEmpty())
    }

    @Test fun `concurrent refreshes queue one narrator event`() = runBlocking {
        work(); voice("Марта Осіння"); store().subscribeNarrators(title)
        voice("Остап Верес")
        coroutineScope { List(2) { async { store().reconcile() } }.awaitAll() }
        assertEquals(1, store().pendingNarratorArrivals().size)
        val event = store().pendingNarratorArrivals().single()
        store().acknowledgeNarrator(event.id)
        coroutineScope { List(2) { async { store().reconcile() } }.awaitAll() }
        assertTrue(store().pendingNarratorArrivals().isEmpty())
    }

    @Test fun `withdrawal during suspended metadata read cannot queue or resurrect old voice subscription`() = runBlocking {
        work(); voice("Марта Осіння"); store().subscribeNarrators(title)
        voice("Остап Верес", id = "withdrawn-edition")
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val guarded = object : AudiobookDao by dao {
            override suspend fun getEditionsByIds(editionIds: List<String>): List<EditionEntity> {
                val rows = dao.getEditionsByIds(editionIds)
                entered.complete(Unit)
                release.await()
                return rows
            }
        }
        val pending = async { SeriesGapSubscriptions(context, guarded).reconcile() }
        entered.await()
        store().unsubscribeNarrators(title)
        // The stale scan saw a rendition absent from the new consent baseline.
        // Checking only the series name would now replay it into the new subscription.
        dao.deleteEditionById("withdrawn-edition")
        assertTrue(store().subscribeNarrators(title))
        release.complete(Unit)
        pending.await()
        assertTrue("old subscription token cannot leak through a fresh opt in", store().pendingNarratorArrivals().isEmpty())
        assertTrue(store().isNarratorSubscribed(title))
        voice("Данило Степовий")
        store().reconcile()
        assertEquals(listOf("Данило Степовий"), store().pendingNarratorArrivals().map { it.narrator })
    }

    @Test fun `legacy gap JSON never implicitly subscribes to voice arrivals`() = runBlocking {
        work(); work("work-three", 3); voice("Марта Осіння")
        val old = """{"subscriptions":[{"title":"$title","token":"legacy-token","gaps":[[2,2]]}],"events":[]}"""
        assertTrue(context.getSharedPreferences("series_gap_subscriptions", Context.MODE_PRIVATE)
            .edit().putString("state", old).commit())
        voice("Остап Верес"); work("work-two", 2)
        assertFalse(store().isNarratorSubscribed(title))
        assertEquals(2, store().reconcile().single().part)
        assertTrue(store().pendingNarratorArrivals().isEmpty())
        assertTrue(store().isSubscribed(title))
    }

    @Test fun `opaque shared narrator ids wait for named Edition evidence and notify once`() = runBlocking {
        work()
        assertTrue(store().subscribeNarrators(title))
        dao.mergeEditionFacet(
            editionId = "shared-rendition", workId = "work-one", narratorId = "narrator-1",
            language = "uk", durationSeconds = null, durationBucketId = null, chapterCount = null,
            isAbridged = null, availabilityAvailable = null, availabilityObservedAtMillis = null,
            availabilityTtlSeconds = null, updatedAt = 1L
        )
        store().reconcile()
        assertTrue("opaque person ids are not voice names", store().pendingNarratorArrivals().isEmpty())
        voice("Оповідач", id = "shared-rendition")
        store().reconcile()
        val event = store().pendingNarratorArrivals().single()
        assertEquals("Оповідач", event.narrator)
        store().acknowledgeNarrator(event.id)
        store().reconcile()
        assertTrue(store().pendingNarratorArrivals().isEmpty())
    }

    @Test fun `empty series does not invent a voice subscription`() = runBlocking {
        assertFalse(store().subscribeNarrators(title))
        assertFalse(store().isNarratorSubscribed(title))
    }

    @Test fun `gap withdrawal invalidates a suspended initial opt in across instances`() = runBlocking {
        assertInitialOptInWithdrawn(narrators = false, clearAll = false)
    }

    @Test fun `voice withdrawal invalidates a suspended initial opt in across instances`() = runBlocking {
        assertInitialOptInWithdrawn(narrators = true, clearAll = false)
    }

    @Test fun `global clear invalidates a suspended initial gap opt in across instances`() = runBlocking {
        assertInitialOptInWithdrawn(narrators = false, clearAll = true)
    }

    @Test fun `global clear invalidates a suspended initial voice opt in across instances`() = runBlocking {
        assertInitialOptInWithdrawn(narrators = true, clearAll = true)
    }

    private suspend fun assertInitialOptInWithdrawn(narrators: Boolean, clearAll: Boolean) = coroutineScope {
        work(); work("work-three", 3); voice("Марта Осіння")
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val guarded = object : AudiobookDao by dao {
            override suspend fun seriesMembersForTitle(title: String): List<com.slukhayka.audiobooks.data.db.SeriesMemberEntity> {
                val rows = dao.seriesMembersForTitle(title)
                entered.complete(Unit)
                release.await()
                return rows
            }
        }
        val subscribing = SeriesGapSubscriptions(context, guarded)
        val pending = async {
            if (narrators) subscribing.subscribeNarrators(title) else subscribing.subscribe(title)
        }
        try {
            kotlinx.coroutines.withTimeout(5_000L) { entered.await() }
            val withdrawing = store()
            assertFalse(withdrawing.isSubscribed(title))
            assertFalse(withdrawing.isNarratorSubscribed(title))
            if (clearAll) withdrawing.clear()
            else if (narrators) withdrawing.unsubscribeNarrators(title)
            else withdrawing.unsubscribe(title)
        } finally {
            release.complete(Unit)
        }
        assertFalse("withdrawn initial consent must report failure", pending.await())
        assertFalse("reopening cannot restore the gap opt in", store().isSubscribed(title))
        assertFalse("reopening cannot restore the voice opt in", store().isNarratorSubscribed(title))
        work("work-two", 2); voice("Остап Верес")
        assertTrue(store().reconcile().isEmpty())
        assertTrue(store().pendingArrivals().isEmpty())
        assertTrue(store().pendingNarratorArrivals().isEmpty())
        assertEquals(0, dao.countLibraryEntries())
    }

}
