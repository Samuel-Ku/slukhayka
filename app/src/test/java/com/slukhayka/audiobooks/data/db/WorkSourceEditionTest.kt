package com.slukhayka.audiobooks.data.db

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.slukhayka.audiobooks.data.catalog.SourceCatalog
import com.slukhayka.audiobooks.data.imports.LibraryImport
import kotlinx.coroutines.runBlocking
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executor
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = android.app.Application::class)
class WorkSourceEditionTest {
    private lateinit var db: AudiobookDatabase
    private lateinit var dao: AudiobookDao
    private lateinit var catalog: SourceCatalog
    private val statements = CopyOnWriteArrayList<String>()

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, AudiobookDatabase::class.java).allowMainThreadQueries()
            .setQueryCallback({ sql, _ -> statements += sql }, Executor { it.run() }).build()
        dao = db.audiobookDao()
        catalog = SourceCatalog(dao, emptyList(), LibraryImport(dao, context, emptyList()))
    }

    @After
    fun tearDown() = db.close()

    private suspend fun write(source: String, narrator: String, language: String) = catalog.writeWorkEdition(
        sourceId = source, title = "Кобзар", author = "Тарас Шевченко", narrator = narrator,
        sourceUrl = "https://example.test/$source", language = language
    ).work.id

    @Test
    fun `duration repair follows source ownership after collisions and rekeys`() = runBlocking {
        val sources = listOf(
            SourceEntity("site-ed-2", "b", "ed", "site", "https://example.test/1"),
            SourceEntity("retained-id", "b", "ed", "site", "https://example.test/2"),
            SourceEntity("other-ed", "other", "different", "other", "https://example.test/3")
        )
        dao.insertSources(sources)
        dao.insertTracks(sources.map { SourceTrackEntity("track-" + it.id, it.id, 0, it.url) })
        assertEquals(2, dao.countDistinctTracksForEdition("ed"))
        assertEquals(1, dao.countDistinctTracksForEdition("different"))
    }

    @Test
    fun `entry and catalog writes preserve listener choices on pre upsert SQLite`() = runBlocking {
        suspend fun insert(id: String, title: String) = dao.insertCatalogBookIfNotTombstoned(
            id, title, "Writer", "", "", 0, null, "", "https://example.test/$id", false, 0L, 0, 0f, null
        )
        dao.insertTombstone(TombstoneEntity("deleted"))
        insert("deleted", "Deleted")
        assertFalse(dao.hasAudiobookRow("deleted"))
        insert("b", "Saved")
        insert("b", "Replacement")
        dao.upsertLibraryEntry("b", "w", true, 9L, 0.1f, "DOWNLOADING", origin = "EXPLICIT_IMPORT")
        dao.upsertEntryDownloadProgress("b", 0.7f)
        dao.upsertLibraryEntry("b", "w2", false, 10L, 0f, preserveExistingDownloads = true, origin = "CATALOG_SYNC")
        assertEquals("Saved", dao.getAudiobookById("b")!!.title)
        assertEquals(LibraryEntryEntity("b", "w2", "EXPLICIT_IMPORT", true, 9L, 0.7f, "DOWNLOADING"),
            dao.libraryEntryById("b"))
        dao.upsertEntryDownloadProgress("new", 0.2f)
        assertEquals(LibraryEntryEntity("new", "new", createdAt = 0L, downloadProgress = 0.2f),
            dao.libraryEntryById("new"))
        assertFalse(statements.any { it.contains("ON CONFLICT(", ignoreCase = true) })
    }

    @Test
    fun `facet writes keep separate metadata and availability clocks on pre upsert SQLite`() = runBlocking {
        dao.mergeWorkFacet("w", null, 20L)
        dao.mergeWorkFacet("w", "a", 10L)
        dao.mergeWorkFacet("w", "other", 15L)
        dao.mergeAuthorFacet("a", "Alice", "alice", 30L)
        dao.mergeAuthorFacet("a", "Wrong", "wrong", 20L)
        assertEquals("Alice", dao.authorForWork("w")!!.displayName)
        dao.mergeEditionFacet("e", "w", "n", null, 90L, null, 1, false, true, 20L, 60L, 30L)
        dao.mergeEditionFacet("e", "w", null, "uk", null, null, null, null, false, 10L, 0L, 40L)
        assertEquals(EditionFacetEntity("e", "w", "n", "uk", 90L, null, 1, false, true, 20L, 60L, 40L),
            dao.getEditionFacet("e"))
        dao.mergeEditionFacet("e", "w", null, null, null, null, null, null, false, 25L, 45L, 5L)
        assertEquals(EditionFacetEntity("e", "w", "n", "uk", 90L, null, 1, false, false, 25L, 45L, 40L),
            dao.getEditionFacet("e"))
        assertFalse(statements.any { it.contains("ON CONFLICT(", ignoreCase = true) })
    }

    @Test
    fun `two carriers retain their own voice and language while an unproved carrier stays null`() = runBlocking {
        val workId = write("first", "Голос один", "uk")
        write("second", "Voice two", "en")
        write("legacy", "", "")
        val claims = dao.getWorkSourcesForWorkSync(workId).associateBy { it.sourceId }
        val first = dao.getEditionById(claims.getValue("first").editionId!!)!!
        val second = dao.getEditionById(claims.getValue("second").editionId!!)!!
        assertEquals("Голос один", first.narrator)
        assertEquals("uk", first.language)
        assertEquals("Voice two", second.narrator)
        assertEquals("en", second.language)
        assertNull(claims.getValue("legacy").editionId)
        assertEquals(3, claims.size)
    }

    @Test
    fun `partial repeats preserve proven rendition and listener state`() = runBlocking {
        val workId = write("first", "Голос один", "uk")
        val editionId = dao.getWorkSourcesForWorkSync(workId).single().editionId!!
        dao.upsertLibraryEntry("owned", workId, true, 10L, 0.6f, origin = "EXPLICIT_SAVE")
        val entry = dao.libraryEntryById("owned")
        val progress = PlaybackProgressEntity(editionId, "owned", currentChapterIndex = 2,
            currentPositionSeconds = 123, lastListenedAt = 42, preferredSpeed = 1.5f)
        dao.savePlaybackProgress(progress)
        write("first", "", "uk")
        write("first", "", "")
        assertEquals(editionId, dao.getWorkSourcesForWorkSync(workId).single().editionId)
        assertEquals(entry, dao.libraryEntryById("owned"))
        assertEquals(progress, dao.getPlaybackProgressSyncByEdition(editionId))
    }

    @Test
    fun `same URL with incompatible voice or language clears only the disputed carrier evidence`() = runBlocking {
        val workId = write("first", "Голос один", "uk")
        write("second", "Voice two", "en")
        val second = dao.getWorkSourcesForWorkSync(workId).first { it.sourceId == "second" }
        write("first", "Інший голос", "uk")
        assertNull(dao.getWorkSourcesForWorkSync(workId).first { it.sourceId == "first" }.editionId)
        assertEquals(second, dao.getWorkSourcesForWorkSync(workId).first { it.sourceId == "second" })
        write("first", "Голос один", "uk")
        write("first", "Голос один", "en")
        assertNull(dao.getWorkSourcesForWorkSync(workId).first { it.sourceId == "first" }.editionId)
    }

    @Test
    fun `automatic A B B and A B A repeats cannot clear a carrier conflict`() = runBlocking {
        val workId = write("first", "Голос A", "uk")
        write("second", "Інший голос", "en")
        val other = dao.getWorkSourcesForWorkSync(workId).first { it.sourceId == "second" }
        write("first", "Голос B", "uk")
        for (voice in listOf("Голос B", "Голос A", "", "Голос B")) {
            write("first", voice, "uk")
            val disputed = dao.getWorkSourcesForWorkSync(workId).first { it.sourceId == "first" }
            assertNull(disputed.editionId)
            assertTrue(disputed.editionEvidenceConflict)
            assertEquals(other, dao.getWorkSourceById(other.id))
        }
    }

    @Test
    fun `known language can acquire a voice from the same carrier`() = runBlocking {
        val workId = write("first", "", "uk")
        write("first", "Голос один", "uk")
        val id = dao.getWorkSourcesForWorkSync(workId).single().editionId!!
        assertEquals("Голос один", dao.getEditionById(id)!!.narrator)
    }

    @Test
    fun `missing or foreign edition is never accepted as carrier evidence`() = runBlocking {
        val workId = write("legacy", "", "")
        val claim = dao.getWorkSourcesForWorkSync(workId).single()
        dao.insertEdition(EditionEntity(id = "foreign", workId = "other-work", narrator = "Сусід"))
        dao.safeUpsertWorkSource(claim.copy(editionId = "foreign"))
        assertNull(dao.getWorkSourcesForWorkSync(workId).single().editionId)
        dao.safeUpsertWorkSource(claim.copy(editionId = "missing"))
        assertNull(dao.getWorkSourcesForWorkSync(workId).single().editionId)
    }

    @Test
    fun `a partial repeat drops a prior edition whose Work owner changed`() = runBlocking {
        verifyStaleEvidence(movedEntry = false)
    }

    @Test
    fun `a partial repeat drops a prior edition whose library entry moved to another Work`() = runBlocking {
        verifyStaleEvidence(movedEntry = true)
    }

    private suspend fun verifyStaleEvidence(movedEntry: Boolean) {
        val workId = write("first", "Голос один", "uk")
        val claim = dao.getWorkSourceById(dao.getWorkSourcesForWorkSync(workId).single().id)!!
        val edition = dao.getEditionById(claim.editionId!!)!!
        val other = WorkEntity("other-work", "other-key", "Інший твір", "Автор")
        dao.upsertWork(other)
        if (movedEntry) {
            dao.upsertLibraryEntry("moved-entry", workId, true, 10L, 0f)
            dao.insertEdition(edition.copy(workId = "moved-entry"))
            dao.upsertLibraryEntry("moved-entry", other.id, true, 10L, 0f)
        } else {
            dao.insertEdition(edition.copy(workId = other.id))
        }
        val foreign = WorkSourceEntity("foreign-proof", other.id, "other", claim.sourceUrl, editionId = edition.id)
        dao.upsertWorkSource(foreign)
        val moved = dao.getEditionById(edition.id)

        write("first", "", "")

        assertNull(dao.getWorkSourceById(claim.id)!!.editionId)
        assertEquals(foreign, dao.getWorkSourceById(foreign.id))
        assertEquals(moved, dao.getEditionById(edition.id))
    }

    @Test
    fun `an occupied ID never overwrites another Work or another carrier`() = runBlocking {
        val workId = write("first", "Голос один", "uk")
        val claim = dao.getWorkSourcesForWorkSync(workId).single()
        val other = WorkEntity("other-work", "other-key", "Інший твір", "Автор")
        dao.upsertWork(other)
        assertFalse(dao.safeUpsertWorkSource(claim.copy(workId = other.id)))
        assertFalse(dao.safeUpsertWorkSource(claim.copy(sourceId = "other")))
        assertFalse(dao.safeUpsertWorkSource(claim.copy(sourceUrl = "https://example.test/other")))
        assertEquals(claim, dao.getWorkSourceById(claim.id))
        assertEquals(emptyList<WorkSourceEntity>(), dao.getWorkSourcesForWorkSync(other.id))

        val edition = EditionEntity("other-edition", other.id, narrator = "Інший голос")
        dao.insertEdition(edition)
        assertTrue(dao.upsertSubmissionWorkSource(claim.copy(workId = other.id, editionId = edition.id)))
        assertEquals(claim, dao.getWorkSourceById(claim.id))
        assertEquals(edition.id, dao.getWorkSourceById("${claim.id}-1")!!.editionId)
    }

    @Test
    fun `a simple upsert reads its carrier by primary key among ten thousand other Works`() = runBlocking {
        val workId = write("first", "Голос один", "uk")
        val claim = dao.getWorkSourcesForWorkSync(workId).single()
        db.openHelper.writableDatabase.execSQL(
            "WITH RECURSIVE n(i) AS (SELECT 1 UNION ALL SELECT i+1 FROM n WHERE i<10000) " +
                "INSERT INTO works (id,mergeKey,title,author,addedAt) SELECT 'bulk-'||i,'key-'||i,'Title','Author',1 FROM n"
        )
        db.openHelper.writableDatabase.execSQL(
            "INSERT INTO work_sources (id,workId,sourceId,sourceUrl,streamOnly,addedAt) " +
                "SELECT id,id,'bulk','https://bulk.test/'||id,0,1 FROM works WHERE id LIKE 'bulk-%'"
        )
        statements.clear()

        dao.upsertWorkSource(claim.copy(catalogDescription = "Оновлений опис"))

        val carrierReads = statements.filter { it.trimStart().startsWith("SELECT", ignoreCase = true) && it.contains("work_sources") }
        assertEquals(1, carrierReads.size)
        assertTrue(carrierReads.single().contains("WHERE id ="))
        assertEquals(claim.editionId, dao.getWorkSourceById(claim.id)!!.editionId)
    }

    @Test
    fun `matching voice and language do not prove that two concrete editions are interchangeable`() = runBlocking {
        val workId = write("first", "Голос один", "uk")
        val claim = dao.getWorkSourcesForWorkSync(workId).single()
        val original = dao.getEditionById(claim.editionId!!)!!
        val other = original.copy(id = "other-topology", totalChapters = 20)
        dao.insertEdition(other)
        dao.safeUpsertWorkSource(claim.copy(editionId = other.id))
        assertNull(dao.getWorkSourcesForWorkSync(workId).single().editionId)
        assertEquals(original, dao.getEditionById(original.id))
    }

    @Test
    fun `bulk edition cleanup clears links without removing source claims`() = runBlocking {
        val workId = write("first", "Голос один", "uk")
        write("second", "Voice two", "en")
        val claims = dao.getWorkSourcesForWorkSync(workId)
        dao.deleteEditionsForWork(workId)
        assertEquals(claims.map { it.copy(editionId = null) }, dao.getWorkSourcesForWorkSync(workId))
    }

    @Test
    fun `volume reconciliation preserves source evidence even when the target claim arrived first`() = runBlocking {
        val title = "Хроніки Корума: Меч"
        val author = "Майкл Муркок"
        val legacyKey = com.slukhayka.audiobooks.data.merge.MergeKey.keyFor(title, author)
        val targetKey = com.slukhayka.audiobooks.data.merge.MergeKey.catalogKeyFor(title, author, "Хроніки Корума")
        val legacy = WorkEntity(legacyKey, legacyKey, title, author)
        val target = legacy.copy(id = targetKey, mergeKey = targetKey, seriesTitle = "Хроніки Корума")
        dao.upsertWork(legacy)
        dao.upsertWork(target)
        val edition = EditionEntity("volume-edition", legacy.id, narrator = "Голос", language = "uk", addedAt = 17L)
        dao.insertEdition(edition)
        val url = "https://example.test/volume"
        val old = WorkSourceEntity("old-claim", legacy.id, "first", url, editionId = edition.id)
        dao.upsertWorkSource(old)
        val foreignEdition = EditionEntity("foreign-volume", legacy.id, narrator = "Інший голос", language = "en", addedAt = 17L)
        dao.insertEdition(foreignEdition)
        val foreign = old.copy(id = "foreign-claim", sourceId = "other", editionId = foreignEdition.id)
        dao.upsertWorkSource(foreign)
        val targetClaim = old.copy(id = "${target.id}|first|${Integer.toHexString(url.hashCode())}",
            workId = target.id, editionId = null, catalogDescription = "Свіжі дані")
        dao.upsertWorkSource(targetClaim)
        val progress = PlaybackProgressEntity(edition.id, "owned", currentPositionSeconds = 123, lastListenedAt = 42)
        dao.savePlaybackProgress(progress)

        dao.reconcileCatalogVolume(target, "first", url)

        assertEquals(listOf(foreign), dao.getWorkSourcesForWorkSync(legacy.id))
        assertEquals(foreignEdition, dao.getEditionById(foreignEdition.id))
        assertEquals(targetClaim.copy(editionId = edition.id), dao.getWorkSourcesForWorkSync(target.id).single())
        assertEquals(edition.copy(workId = target.id), dao.getEditionById(edition.id))
        assertEquals(progress, dao.getPlaybackProgressSyncByEdition(edition.id))
    }

    @Test
    fun `a catalogue edition shared with another volume is not relabelled as proof for the moved volume`() = runBlocking {
        val title = "Хроніки Корума: Меч"
        val author = "Майкл Муркок"
        val key = com.slukhayka.audiobooks.data.merge.MergeKey.keyFor(title, author)
        val targetKey = com.slukhayka.audiobooks.data.merge.MergeKey.catalogKeyFor(title, author, "Хроніки Корума")
        val legacy = WorkEntity(key, key, title, author)
        val target = legacy.copy(id = targetKey, mergeKey = targetKey, seriesTitle = "Хроніки Корума")
        dao.upsertWork(legacy)
        dao.upsertWork(target)
        val edition = EditionEntity("fused-edition", legacy.id, narrator = "Голос", language = "uk", addedAt = 17L)
        dao.insertEdition(edition)
        val moved = WorkSourceEntity("moved", legacy.id, "first", "https://example.test/one", editionId = edition.id)
        val retained = moved.copy(id = "retained", sourceUrl = "https://example.test/two")
        dao.upsertWorkSource(moved)
        dao.upsertWorkSource(retained)
        val foreignWork = WorkEntity("foreign-work", "foreign-key", "Інший твір", "Автор")
        dao.upsertWork(foreignWork)
        val foreignEdition = EditionEntity("foreign-edition", foreignWork.id, narrator = "Інший голос", addedAt = 17L)
        dao.insertEdition(foreignEdition)
        val collision = moved.copy(
            id = "${target.id}|${moved.sourceId}|${Integer.toHexString(moved.sourceUrl.hashCode())}",
            workId = foreignWork.id, editionId = foreignEdition.id
        )
        dao.upsertWorkSource(collision)

        dao.reconcileCatalogVolume(target, moved.sourceId, moved.sourceUrl)

        assertNull(dao.getWorkSourcesForWorkSync(target.id).single().editionId)
        assertEquals(listOf(retained), dao.getWorkSourcesForWorkSync(legacy.id))
        assertEquals(edition, dao.getEditionById(edition.id))
        assertEquals(collision, dao.getWorkSourceById(collision.id))
        assertEquals("${collision.id}-1", dao.getWorkSourcesForWorkSync(target.id).single().id)
        assertEquals(foreignEdition, dao.getEditionById(foreignEdition.id))
    }

    @Test
    fun `removing a personal copy preserves its catalogue proof and the other narration state`() = runBlocking {
        verifyRemoval(deleteFiles = false)
    }

    @Test
    fun `deleting a personal copy preserves its catalogue proof and the other narration state`() = runBlocking {
        verifyRemoval(deleteFiles = true)
    }

    private suspend fun verifyRemoval(deleteFiles: Boolean) {
        val workId = write("first", "Голос один", "uk")
        write("second", "Voice two", "en")
        val claims = dao.getWorkSourcesForWorkSync(workId)
        val firstId = claims.first { it.sourceId == "first" }.editionId!!
        val secondId = claims.first { it.sourceId == "second" }.editionId!!
        val first = dao.getEditionById(firstId)!!
        val second = dao.getEditionById(secondId)!!
        val book = AudiobookEntity("owned", "Кобзар", "Тарас Шевченко", "Голос один", "", 0,
            genre = "", sourceUrl = "https://example.test/first")
        dao.insertAudiobooks(listOf(book, book.copy(id = "other-owned", narrator = "Voice two")))
        dao.upsertLibraryEntry("owned", workId, true, 10L, 0f)
        dao.upsertLibraryEntry("other-owned", workId, true, 20L, 0f)
        dao.insertEdition(first.copy(workId = "owned"))
        dao.insertEdition(second.copy(workId = "other-owned"))
        val progress = PlaybackProgressEntity(secondId, "other-owned", currentPositionSeconds = 456, lastListenedAt = 42)
        dao.savePlaybackProgress(progress)
        val otherEntry = dao.libraryEntryById("other-owned")
        val entries = com.slukhayka.audiobooks.data.entries.LibraryEntries(dao, emptyList())

        if (deleteFiles) entries.deleteBook("owned") else entries.removeFromLibrary("owned")

        assertNull(dao.libraryEntryById("owned"))
        assertNull(dao.getAudiobookById("owned"))
        assertEquals(claims, dao.getWorkSourcesForWorkSync(workId))
        assertEquals(first.copy(workId = workId), dao.getEditionById(firstId))
        assertEquals(second.copy(workId = "other-owned"), dao.getEditionById(secondId))
        assertEquals(otherEntry, dao.libraryEntryById("other-owned"))
        assertEquals(progress, dao.getPlaybackProgressSyncByEdition(secondId))
    }

    @Test
    fun `enumeration preserves a proven rekeyed edition and never copies it onto another carrier`() = runBlocking {
        val workId = write("first", "Голос один", "uk")
        val claim = dao.getWorkSourcesForWorkSync(workId).single()
        val old = dao.getEditionById(claim.editionId!!)!!
        val moved = old.copy(id = "rekeyed-edition")
        dao.insertEdition(moved)
        dao.reparentWorkSourceEditions(old.id, moved.id)
        dao.deleteEditionById(old.id)
        val progress = PlaybackProgressEntity(moved.id, "owned", currentPositionSeconds = 321, lastListenedAt = 42)
        dao.savePlaybackProgress(progress)

        write("first", "Голос один", "uk")
        write("other", "", "")

        val claims = dao.getWorkSourcesForWorkSync(workId).associateBy { it.sourceId }
        assertEquals(moved.id, claims.getValue("first").editionId)
        assertNull(claims.getValue("other").editionId)
        assertNull(dao.getEditionById(old.id))
        assertEquals(progress, dao.getPlaybackProgressSyncByEdition(moved.id))
    }

    @Test
    fun `edition refresh retains evidence and cleanup leaves the legacy carrier usable`() = runBlocking {
        val workId = write("first", "Голос один", "uk")
        val claim = dao.getWorkSourcesForWorkSync(workId).single()
        val edition = dao.getEditionById(claim.editionId!!)!!
        dao.insertEdition(edition.copy(totalChapters = 10))
        assertEquals(claim, dao.getWorkSourcesForWorkSync(workId).single())
        dao.deleteEditionById(edition.id)
        assertEquals(claim.copy(editionId = null), dao.getWorkSourcesForWorkSync(workId).single())
        assertEquals(workId, dao.getWorkById(workId)!!.id)
    }
    @Test
    fun `selected mirror Edition chooses its proven carrier without physical Sources`() = runBlocking {
        val workId = "mirror-selection"
        dao.upsertWork(WorkEntity(workId, workId, "Межі голосів", "Автор"))
        val a = EditionEntity("voice-a", workId, language = "uk", narrator = "Голос А", addedAt = 1L)
        val b = EditionEntity("voice-b", workId, language = "pl", narrator = "Голос Б", addedAt = 1L)
        dao.insertEdition(a); dao.insertEdition(b)
        val first = WorkSourceEntity("local-a", workId, "local", "file:///voice-a", editionId = a.id)
        val second = WorkSourceEntity("remote-b", workId, "soundbooks", "https://sound-books.net/voice-b", editionId = b.id)
        dao.upsertWorkSource(first); dao.upsertWorkSource(second)
        assertTrue(dao.getSourcesForEditionSync(a.id).isEmpty())
        assertTrue(dao.getSourcesForEditionSync(b.id).isEmpty())
        val browse = catalog.workSourcesForWork(workId)
        assertEquals(first.id, browse.first().id)
        assertEquals(setOf(first.id, second.id), browse.map { it.id }.toSet())
        assertEquals(listOf(second), catalog.workSourcesForWork(workId, selectedEditionId = b.id))
        assertEquals(listOf(first), catalog.workSourcesForWork(workId, selectedEditionId = a.id))
        assertEquals(browse, catalog.workSourcesForWork(workId))
    }

    @Test
    fun `strict mirror selection excludes unknown conflicting foreign and stale Edition ownership`() = runBlocking {
        val workId = "selected-owner"
        val foreign = "foreign-owner"
        dao.upsertWork(WorkEntity(workId, workId, "Власник", "Автор"))
        dao.upsertWork(WorkEntity(foreign, foreign, "Інший", "Автор"))
        val chosen = EditionEntity("selected-edition", workId, language = "pl", narrator = "Голос", addedAt = 1L)
        dao.insertEdition(chosen)
        dao.insertEdition(EditionEntity("foreign-edition", foreign, addedAt = 1L))
        val carriers = listOf(
            WorkSourceEntity("good", workId, "soundbooks", "https://example.test/good", editionId = chosen.id),
            WorkSourceEntity("unknown", workId, "sluhayua", "https://example.test/unknown"),
            WorkSourceEntity("conflict", workId, "librivox", "https://example.test/conflict",
                editionId = chosen.id, editionEvidenceConflict = true),
            WorkSourceEntity("foreign", workId, "sluhayua", "https://example.test/foreign", editionId = "foreign-edition"),
            WorkSourceEntity("missing", workId, "soundbooks", "https://example.test/missing", editionId = "absent-edition")
        )
        carriers.forEach { dao.replaceWorkSource(it) }
        assertEquals(listOf(carriers.first()), catalog.workSourcesForWork(workId, selectedEditionId = chosen.id))
        assertTrue(catalog.workSourcesForWork(workId, selectedEditionId = "foreign-edition").isEmpty())
        assertTrue(catalog.workSourcesForWork(workId, selectedEditionId = "absent-edition").isEmpty())
        assertEquals(carriers.map { it.id }.toSet(), catalog.workSourcesForWork(workId).map { it.id }.toSet())
        dao.insertEdition(chosen.copy(workId = foreign))
        assertTrue(catalog.workSourcesForWork(workId, selectedEditionId = chosen.id).isEmpty())
        assertEquals(carriers.map { it.id }.toSet(), catalog.workSourcesForWork(workId).map { it.id }.toSet())
    }

}
