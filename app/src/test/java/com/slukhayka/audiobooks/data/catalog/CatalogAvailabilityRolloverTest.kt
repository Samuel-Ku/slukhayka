package com.slukhayka.audiobooks.data.catalog

import androidx.paging.PagingSource
import com.slukhayka.audiobooks.data.facets.EditionFacetDelta
import com.slukhayka.audiobooks.data.facets.LocalFacetDelta
import com.slukhayka.audiobooks.data.facets.WorkFacetDelta
import com.slukhayka.audiobooks.data.facets.WorkFacetFilter
import com.slukhayka.audiobooks.data.imports.LibraryImport
import com.slukhayka.audiobooks.testing.FakeAudiobookDao
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class CatalogAvailabilityRolloverTest {
    @Test fun `active count and both page sorts expire without a database write or source adapter`() = runTest {
        val dao = FakeAudiobookDao()
        val catalog = SourceCatalog(dao, emptyList(), LibraryImport(dao, null, emptyList()),
            feedNowMillis = { testScheduler.currentTime })
        val work = catalog.writeWorkEdition("sluhayua", "Тест чинності", "Автор", "", "https://sluhay.com.ua/ttl").work
        catalog.facetWriter.apply(listOf(LocalFacetDelta(work = WorkFacetDelta(work.id), editions = listOf(
            EditionFacetDelta(editionId = "ttl-edition", workId = work.id, narratorId = "voice-a", language = "uk",
                availabilityAvailable = true, availabilityObservedAtMillis = 0L,
                availabilityTtlSeconds = 1L, updatedAt = 1L)
        ))))
        val filter = WorkFacetFilter(narratorIds = setOf("voice-a"), catalogLanguages = setOf("uk"), playableNow = true)
        val counts = mutableListOf<Int>()
        val pages = mutableListOf<Pair<Int, Int>>()
        val countJob = backgroundScope.launch { catalog.filteredWorkCount(filter).collect { counts += it } }
        val pageJob = backgroundScope.launch {
            catalog.workFeedQueryTimes(filter).collect {
                suspend fun size(byTitle: Boolean): Int {
                    val source = if (byTitle) catalog.pagedWorkFeedByTitle(filter) else catalog.pagedWorkFeedRecent(filter)
                    val page = source.load(PagingSource.LoadParams.Refresh(null, 30, false)) as PagingSource.LoadResult.Page
                    return page.data.size
                }
                pages += size(false) to size(true)
            }
        }
        runCurrent()
        assertEquals(1, counts.last())
        assertEquals(1 to 1, pages.last())
        advanceTimeBy(999); runCurrent()
        assertEquals(1, counts.last())
        advanceTimeBy(1); runCurrent()
        assertEquals(0, counts.last())
        assertEquals(0 to 0, pages.last())
        countJob.cancel(); pageJob.cancel(); runCurrent()
        val countSize = counts.size
        val pageSize = pages.size
        advanceTimeBy(60_000); runCurrent()
        assertEquals(countSize, counts.size)
        assertEquals(pageSize, pages.size)
    }
    @Test fun `future assertion activates at observation time and then expires`() = runTest {
        val dao = FakeAudiobookDao()
        val catalog = SourceCatalog(dao, emptyList(), LibraryImport(dao, null, emptyList()),
            feedNowMillis = { testScheduler.currentTime })
        val work = catalog.writeWorkEdition("sluhayua", "Майбутня перевірка", "Автор", "", "https://sluhay.com.ua/future").work
        catalog.facetWriter.apply(listOf(LocalFacetDelta(work = WorkFacetDelta(work.id), editions = listOf(
            EditionFacetDelta(editionId = "future", workId = work.id, language = "uk",
                availabilityAvailable = true, availabilityObservedAtMillis = 500L,
                availabilityTtlSeconds = 1L, updatedAt = 1L)
        ))))
        val counts = mutableListOf<Int>()
        val job = backgroundScope.launch {
            catalog.filteredWorkCount(WorkFacetFilter(playableNow = true)).collect { counts += it }
        }
        runCurrent()
        assertEquals(0, counts.last())
        advanceTimeBy(500); runCurrent()
        assertEquals(1, counts.last())
        advanceTimeBy(1_000); runCurrent()
        assertEquals(0, counts.last())
        job.cancel()
    }

    @Test fun `unrelated language in the same Work and unrelated genre do not refresh active query`() = runTest {
        val dao = FakeAudiobookDao()
        val catalog = SourceCatalog(dao, emptyList(), LibraryImport(dao, null, emptyList()),
            feedNowMillis = { testScheduler.currentTime })
        val fantasy = catalog.writeWorkEdition("sluhayua", "Фентезі", "Автор", "", "https://sluhay.com.ua/fantasy",
            genreTexts = listOf("Фентезі")).work
        val detective = catalog.writeWorkEdition("sluhayua", "Детектив", "Автор", "", "https://sluhay.com.ua/detective",
            genreTexts = listOf("Детектив")).work
        suspend fun assertion(id: String, workId: String, language: String, ttl: Long) {
            catalog.facetWriter.apply(listOf(LocalFacetDelta(work = WorkFacetDelta(workId), editions = listOf(
                EditionFacetDelta(editionId = id, workId = workId, language = language,
                    availabilityAvailable = true, availabilityObservedAtMillis = 0L,
                    availabilityTtlSeconds = ttl, updatedAt = 1L)
            ))))
        }
        assertion("uk-fantasy", fantasy.id, "uk", 10L)
        assertion("pl-fantasy", fantasy.id, "pl", 1L)
        assertion("uk-detective", detective.id, "uk", 2L)
        val times = mutableListOf<Long>()
        val job = backgroundScope.launch {
            catalog.workFeedQueryTimes(WorkFacetFilter(playableNow = true,
                genreIds = setOf("fantasy"), catalogLanguages = setOf("uk"))).collect { times += it }
        }
        runCurrent()
        advanceTimeBy(2_000); runCurrent()
        assertEquals(listOf(0L), times)
        advanceTimeBy(8_000); runCurrent()
        assertEquals(listOf(0L, 10_000L), times)
        job.cancel()
    }

    @Test fun `another narrator deadline does not wake the selected voice query`() = runTest {
        val dao = FakeAudiobookDao()
        val catalog = SourceCatalog(dao, emptyList(), LibraryImport(dao, null, emptyList()),
            feedNowMillis = { testScheduler.currentTime })
        val work = catalog.writeWorkEdition("sluhayua", "Голоси", "Автор", "", "https://sluhay.com.ua/voices").work
        catalog.facetWriter.apply(listOf(LocalFacetDelta(work = WorkFacetDelta(work.id), editions = listOf(
            EditionFacetDelta(editionId = "selected", workId = work.id, narratorId = "voice-a", language = "uk",
                availabilityAvailable = true, availabilityObservedAtMillis = 0L,
                availabilityTtlSeconds = 10L, updatedAt = 1L),
            EditionFacetDelta(editionId = "other", workId = work.id, narratorId = "voice-b", language = "uk",
                availabilityAvailable = true, availabilityObservedAtMillis = 0L,
                availabilityTtlSeconds = 1L, updatedAt = 1L)
        ))))
        val times = mutableListOf<Long>()
        val job = backgroundScope.launch {
            catalog.workFeedQueryTimes(WorkFacetFilter(narratorIds = setOf("voice-a"), playableNow = true))
                .collect { times += it }
        }
        runCurrent()
        advanceTimeBy(1_000); runCurrent()
        assertEquals(listOf(0L), times)
        advanceTimeBy(9_000); runCurrent()
        assertEquals(listOf(0L, 10_000L), times)
        job.cancel()
    }

}
