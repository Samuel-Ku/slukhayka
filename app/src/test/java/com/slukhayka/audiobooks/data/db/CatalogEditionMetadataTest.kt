package com.slukhayka.audiobooks.data.db

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class CatalogEditionMetadataTest {
    private lateinit var db: AudiobookDatabase
    private lateinit var dao: AudiobookDao

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), AudiobookDatabase::class.java)
            .allowMainThreadQueries().build()
        dao = db.audiobookDao()
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun blankKeyMatchesEitherTableWhenTheOtherIsEmpty() = runBlocking {
        dao.upsertWork(WorkEntity("a", "", "First", "Author"))
        dao.upsertWork(WorkEntity("b", "", "Second", "Author"))
        val keys = listOf("")
        assertEquals(emptyList<CatalogEditionMetadata>(), dao.catalogEditionMetadataForKeys(keys))

        dao.mergeEditionFacet("facet", "a", null, "uk", 42, null, null, null, null, null, null, 0)
        assertEquals(
            listOf(CatalogEditionMetadata("a", "", "facet", "uk", 42)),
            dao.catalogEditionMetadataForKeys(keys)
        )

        dao.deleteEditionFacet("facet")
        dao.insertEdition(EditionEntity("only", "b", "en"))
        assertEquals(
            listOf(CatalogEditionMetadata("b", "", "only", "en", null)),
            dao.catalogEditionMetadataForKeys(keys)
        )
    }

    @Test
    fun keyedMetadataMatchesFilteredCatalogIncludingLibraryIdCollisions() = runBlocking {
        for (id in listOf("a", "b", "c")) {
            dao.upsertWork(WorkEntity(id, if (id == "a") "key" else "", "Title", "Author"))
        }
        dao.upsertLibraryEntry("a", "b", false, 0L, 0f)
        dao.upsertLibraryEntry("copy", "b", false, 0L, 0f)
        dao.insertEdition(EditionEntity("shadowed", "a"))
        dao.insertEdition(EditionEntity("linked", "copy", "en"))
        dao.insertEdition(EditionEntity("direct", "c"))
        dao.insertEdition(EditionEntity("claimed", "c", "en", "Reader", totalDurationSeconds = 12))
        dao.mergeEditionFacet("claimed", "a", "other", "uk", 42, null, null, null, null, null, null, 0)
        dao.mergeEditionFacet("orphan", "b", null, null, null, null, null, null, null, null, null, 0)

        val all = dao.observeCatalogEditionMetadata().first()
        assertEquals(listOf(CatalogEditionMetadata("a", "key", "claimed", "uk", 42, "Reader")),
            dao.catalogEditionMetadataForKeys(listOf("key")))
        for (keys in listOf(emptyList(), listOf("missing"), listOf("b"), listOf("c"),
            listOf("", "a", "key", "a"), List(399) { "miss$it" } + "b")) {
            assertEquals(all.filter { it.workId in keys || it.mergeKey in keys },
                dao.catalogEditionMetadataForKeys(keys))
        }
    }
}
