package com.slukhayka.audiobooks.data.repository

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.slukhayka.audiobooks.data.catalog.SourceCatalog
import com.slukhayka.audiobooks.data.collections.CollectionEntry
import com.slukhayka.audiobooks.data.collections.CollectionList
import com.slukhayka.audiobooks.data.db.AudiobookDatabase
import com.slukhayka.audiobooks.data.db.EditionEntity
import com.slukhayka.audiobooks.data.db.WorkEntity
import com.slukhayka.audiobooks.data.db.WorkSourceEntity
import com.slukhayka.audiobooks.data.facets.ContentLanguagePrefs
import com.slukhayka.audiobooks.data.facets.WorkFacetFilter
import com.slukhayka.audiobooks.data.imports.LibraryImport
import com.slukhayka.audiobooks.data.recommend.recommendationWorksInContentLanguages
import com.slukhayka.audiobooks.data.source.visibleInContentLanguages
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class DiscoveryContentLanguageRestartTest {
    @Test
    fun `offline reopened discovery keeps rendition languages and agrees with recommendation candidates`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val file = "discovery-language-restart.db"
        val preferences = context.getSharedPreferences("content_language_prefs", Context.MODE_PRIVATE)
        context.deleteDatabase(file)
        preferences.edit().clear().commit()
        fun open() = Room.databaseBuilder(context, AudiobookDatabase::class.java, file)
            .allowMainThreadQueries().build()
        var db = open()
        val author = "Автор обсерваторії"
        val renditions = linkedMapOf(
            "known-pair" to listOf("en", "pl"),
            "unknown-pair" to listOf("en", ""),
            "uk-only" to listOf("uk"),
            "no-language" to emptyList()
        )
        try {
            val dao = db.audiobookDao()
            for ((id, languages) in renditions) {
                dao.upsertWork(WorkEntity(id, "$id|author", "Обсерваторія $id", author))
                assertTrue(dao.safeUpsertWorkSource(WorkSourceEntity(
                    id = "$id-source", workId = id,
                    sourceId = if (id == "no-language") "soundbooks" else "librivox",
                    sourceUrl = "https://librivox.org/synthetic-$id"
                )))
                for ((index, language) in languages.withIndex()) {
                    dao.insertEdition(EditionEntity("$id-ed-$index", id, language = language))
                }
            }
            ContentLanguagePrefs(context).setLanguages(setOf("uk"))
            db.close()
            // File-backed Room and preference objects are recreated. No refresh,
            // adapter or HTTP transport can repopulate lost language evidence.
            db = open()
            val reopened = ContentLanguagePrefs(context)
            assertEquals(setOf("uk"), reopened.languages.value)
            val reopenedDao = db.audiobookDao()
            val catalog = SourceCatalog(
                reopenedDao, emptyList(), LibraryImport(reopenedDao, context, emptyList()),
                collectionLists = listOf(CollectionList("observatory", "Обсерваторії",
                    entries = listOf(CollectionEntry(author)))),
                contentLanguageSelection = reopened.languages
            )
            val collection = withTimeout(5_000L) {
                catalog.discoveryCollections.first { lists ->
                    lists.any { it.id == "observatory" && it.books.size == renditions.size }
                }.single { it.id == "observatory" }
            }
            val cards = collection.books
            assertEquals(setOf("en", "pl"), cards.single { it.key == "known-pair" }.editionLanguages)
            assertEquals(setOf("en", ""), cards.single { it.key == "unknown-pair" }.editionLanguages)
            // A whole multilingual provider never claimed one language per Source.
            assertTrue(cards.filter { it.key != "no-language" }.flatMap { it.sources }.all { it.language.isBlank() })
            // Without Edition rows, retain the provider language on the preview.
            assertEquals(null, cards.single { it.key == "no-language" }.editionLanguages)
            assertEquals("uk", cards.single { it.key == "no-language" }.sources.single().language)
            val works = reopenedDao.observeDiscoverableWorks().first()
            val editions = reopenedDao.observeCatalogEditionMetadata().first()
            fun assertSelection(selection: Set<String>, expected: Set<String>) {
                reopened.setLanguages(selection)
                val preview = if (selection.isEmpty() || "uk" in selection) expected else expected - "no-language"
                assertEquals(preview, cards.visibleInContentLanguages(reopened.languages.value).map { it.key }.toSet())
                assertEquals(expected, recommendationWorksInContentLanguages(works, editions,
                    reopened.languages.value).map { it.id }.toSet())
                assertEquals("full collection membership is independent of preview preference",
                    renditions.keys, collection.books.map { it.key }.toSet())
            }
            assertSelection(setOf("uk"), setOf("unknown-pair", "uk-only", "no-language"))
            assertSelection(setOf("en"), setOf("known-pair", "unknown-pair", "no-language"))
            assertSelection(setOf("pl"), setOf("known-pair", "unknown-pair", "no-language"))
            assertSelection(emptySet(), renditions.keys)
            assertEquals(4, catalog.filteredWorkCount(WorkFacetFilter()).first())
        } finally {
            db.close()
            context.deleteDatabase(file)
            preferences.edit().clear().commit()
        }
    }
}
