package com.slukhayka.audiobooks.data.search

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.slukhayka.audiobooks.data.catalog.SourceCatalog
import com.slukhayka.audiobooks.data.db.AudiobookDao
import com.slukhayka.audiobooks.data.db.AudiobookDatabase
import com.slukhayka.audiobooks.data.imports.LibraryImport
import com.slukhayka.audiobooks.data.merge.MergeKey
import com.slukhayka.audiobooks.data.source.SourceRegistry
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * #823 — the search index write-through: every mergeable Work written
 * through the merge-on-write door lands a folded FTS4 row in the same
 * transaction, and the MATCH read finds it by title/author/series/narrator
 * prefix with zero network requests. Cards without a Work identity never
 * materialize; a repeated enumeration is idempotent.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = android.app.Application::class)
class WorkSearchIndexRoomTest {

    private lateinit var context: Context
    private lateinit var db: AudiobookDatabase
    private lateinit var dao: AudiobookDao

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AudiobookDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        dao = db.audiobookDao()
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun catalog() =
        SourceCatalog(dao, emptyList(), LibraryImport(dao, context, emptyList()))

    private fun matchIds(query: String, limit: Int = 50): List<String> =
        runBlocking {
            val match = SearchIndexNormalize.matchQuery(query) ?: return@runBlocking emptyList()
            dao.matchWorkSearch(match, limit)
        }

    @Test
    fun `source supplied descriptions update and rebuild without fabricating library entries`() = runBlocking {
        // Requires #2068 catalogDescription carrier. No owned book or audio is inserted.
        val repo = catalog()
        val written = repo.writeWorkEdition("soundbooks", "Сад місячних карт", "Орися Лугова", "",
            "https://sound-books.net/moon-maps", language = "")
        val workId = written.work.id
        val source = dao.getWorkSourcesForWorkSync(workId).single()
        val originalDescription = "Експедиція знаходить бурштинову обсерваторію серед туманних скель."
        assertTrue(dao.safeUpsertWorkSource(source.copy(catalogDescription = originalDescription)))
        assertEquals(listOf(workId), matchIds("бурштинову обсерваторію"))
        assertEquals(originalDescription, dao.getWorkSourcesForWorkSync(workId).single().catalogDescription)
        assertEquals(0, dao.countLibraryEntries())
        assertTrue(dao.getPersonalAudiobooksOnce().isEmpty())
        assertTrue(dao.getAllAudiobooksOnce().isEmpty())
        org.junit.Assert.assertNull(dao.getEditionForWork(workId))

        val revisedDescription = "Мандрівники шукають порцеляновий маяк на північному узбережжі."
        assertTrue(dao.safeUpsertWorkSource(source.copy(catalogDescription = revisedDescription)))
        assertTrue("replaced source text must not linger", matchIds("бурштинову обсерваторію").isEmpty())
        assertEquals(listOf(workId), matchIds("порцеляновий маяк"))
        dao.deleteWorkSearchRows(workId)
        assertTrue(matchIds("порцеляновий маяк").isEmpty())
        dao.repairWorkSearchIndex(0) { }
        assertEquals("projection repair must use the persisted claim", listOf(workId), matchIds("порцеляновий маяк"))
        assertTrue(matchIds("бурштинову обсерваторію").isEmpty())
        assertTrue("a translation absent from all source claims must not be invented", matchIds("Garden of Moon Maps").isEmpty())
        assertEquals(written.work, dao.getWorkById(workId))
        assertEquals(1, dao.workSearchRowCount())
        assertEquals(0, dao.countLibraryEntries())
        assertTrue(dao.getAllAudiobooksOnce().isEmpty())
    }

    @Test
    fun `removing one source removes only its description on rebuild`() = runBlocking {
        val repo = catalog()
        val first = repo.writeWorkEdition("soundbooks", "Сад місячних карт", "Орися Лугова", "",
            "https://sound-books.net/moon-maps", language = "")
        repo.writeWorkEdition("sluhayua", "Сад місячних карт", "Орися Лугова", "",
            "https://sluhay.com.ua/moon-maps", language = "")
        val sources = dao.getWorkSourcesForWorkSync(first.work.id).associateBy { it.sourceId }
        val removed = sources.getValue("soundbooks")
        val kept = sources.getValue("sluhayua").copy(catalogDescription = "Стежка веде до глиняної фортеці над рікою.")
        assertTrue(dao.safeUpsertWorkSource(removed.copy(catalogDescription = "Дослідники відкривають сапфірову бібліотеку під землею.")))
        assertTrue(dao.safeUpsertWorkSource(kept))
        assertEquals(listOf(first.work.id), matchIds("сапфірову бібліотеку"))
        assertEquals(listOf(first.work.id), matchIds("глиняної фортеці"))
        dao.deleteWorkSourceClaim(removed.id)
        assertTrue("source removal must immediately purge its search text", matchIds("сапфірову бібліотеку").isEmpty())
        assertEquals(listOf(first.work.id), matchIds("глиняної фортеці"))
        dao.deleteWorkSearchRows(first.work.id)
        dao.repairWorkSearchIndex(0) { }
        assertTrue(matchIds("сапфірову бібліотеку").isEmpty())
        assertEquals(listOf(first.work.id), matchIds("глиняної фортеці"))
        assertEquals(listOf(kept), dao.getWorkSourcesForWorkSync(first.work.id))
        assertEquals(1, dao.countWorks())
        assertEquals(1, dao.workSearchRowCount())
        assertEquals(0, dao.countLibraryEntries())
        assertTrue(dao.getAllAudiobooksOnce().isEmpty())
        org.junit.Assert.assertNull(dao.getEditionForWork(first.work.id))
    }

    @Test
    fun `public local search matches supplied description with no narrator and clears only explicit removed text`() = runBlocking {
        val repo = catalog()
        val written = repo.writeWorkEdition("soundbooks", "Ліхтар над затокою", "Марта Осіння", "",
            "https://sound-books.net/lagoon", language = "",
            description = "Мандрівка відкриває кришталеву оранжерею посеред пустелі.")
        repo.writeWorkEdition("sluhayua", "Ліхтар над затокою", "Марта Осіння", "",
            "https://sluhay.com.ua/lagoon", language = "",
            description = "Таємнича майстерня зберігає малахітовий компас для мореплавців.")
        val before = dao.getWorkSourcesForWorkSync(written.work.id).associateBy { it.sourceId }
        val previews = mutableListOf<GlobalSearchUpdate>()
        val found = repo.searchAllSources("кришталеву оранжерею", onUpdate = previews::add)
        assertEquals(listOf(written.work.title), found.map { it.title })
        assertEquals(setOf("soundbooks", "sluhayua"), found.single().sources.map { it.sourceId }.toSet())
        assertTrue(found.single().indexedMatch)
        assertTrue(found.single().narrator.isBlank())
        assertTrue(found.single().narrators.isEmpty())
        assertEquals(listOf(written.work.title), previews.first().results.map { it.title })
        assertTrue(repo.searchAllSources("кришталеву обсерваторію").isEmpty())
        // A sparse write does not revoke a claim. This explicit persisted null does.
        assertTrue(dao.safeUpsertWorkSource(before.getValue("soundbooks").copy(catalogDescription = null)))
        assertTrue(matchIds("кришталеву оранжерею").isEmpty())
        assertTrue(repo.searchAllSources("кришталеву оранжерею").isEmpty())
        assertEquals(listOf(written.work.title), repo.searchAllSources("малахітовий компас").map { it.title })
        assertEquals(before.getValue("sluhayua"), dao.getWorkSourcesForWorkSync(written.work.id).single { it.sourceId == "sluhayua" })
        assertEquals(written.work, dao.getWorkById(written.work.id))
        assertEquals(2, dao.getWorkSourcesForWorkSync(written.work.id).size)
        assertEquals(0, dao.countLibraryEntries())
        assertTrue(dao.getAllAudiobooksOnce().isEmpty())
        org.junit.Assert.assertNull(dao.getEditionForWork(written.work.id))
    }

    @Test
    fun `forbidden source description cannot enrich an honest sibling work search`() = runBlocking {
        val repo = catalog()
        val written = repo.writeWorkEdition("soundbooks", "Вітрила на обрії", "Остап Верес", "",
            "https://sound-books.net/sails", language = "",
            description = "Подорож відкриває сріблястий водоспад на острові.")
        val good = dao.getWorkSourcesForWorkSync(written.work.id).single()
        assertTrue(SourceRegistry.isScam("4read"))
        val rejected = listOf(
            Triple("4read", "https://4read.org/forbidden-description", "обсидіанову піраміду"),
            Triple("sluhay", "https://sluhay.com/private-description", "нефритову печеру"),
            Triple("telegram", "https://t.me/private-description", "аметистову вежу"),
            Triple("unknown-provider", "https://unknown.example/description", "базальтову галерею"),
            Triple("local", "content://documents/private-description", "опалову мозаїку"),
            Triple("soundbooks", "file:///private/description", "смарагдову долину"),
            Triple("soundbooks", "https://synthetic-user:synthetic-pass@sound-books.net/private", "рубінову арку")
        )
        for ((index, rejectedClaim) in rejected.withIndex()) {
            val (sourceId, url, words) = rejectedClaim
            assertTrue(dao.safeUpsertWorkSource(good.copy(id = "forbidden-description-$index", sourceId = sourceId,
                sourceUrl = url, catalogDescription = "Мандрівник знаходить $words за морем.")))
            assertTrue("forbidden provenance $sourceId must not enter FTS", matchIds(words).isEmpty())
            assertTrue(repo.searchAllSources(words).isEmpty())
        }
        assertEquals(listOf(written.work.title), repo.searchAllSources("сріблястий водоспад").map { it.title })
        assertTrue(repo.searchAllSources("сріблястий водоспад").single().sources.any { it.url == good.sourceUrl })
        dao.deleteWorkSearchRows(written.work.id)
        dao.repairWorkSearchIndex(4) { assertEquals(5, it) }
        rejected.forEach { (_, _, words) -> assertTrue(matchIds(words).isEmpty()) }
        assertEquals(listOf(written.work.id), matchIds("сріблястий водоспад"))
    }

    @Test
    fun `version four repair adds persisted catalogue description once`() = runBlocking {
        val written = catalog().writeWorkEdition("soundbooks", "Сторожа узбережжя", "Марта Осіння", "",
            "https://sound-books.net/coast", language = "",
            description = "Схованка містить лазуритовий телескоп у скелястій бухті.")
        val claims = dao.getWorkSourcesForWorkSync(written.work.id)
        dao.deleteWorkSearchRows(written.work.id)
        dao.insertWorkSearchRow(written.work.id, "сторожа узбережжя", "марта осіння", "", "")
        assertTrue(matchIds("лазуритовий телескоп").isEmpty())
        var version = 4
        dao.repairWorkSearchIndex(version) { version = it }
        assertEquals(5, version)
        assertEquals(listOf(written.work.id), matchIds("лазуритовий телескоп"))
        assertEquals(claims, dao.getWorkSourcesForWorkSync(written.work.id))
        assertEquals(written.work, dao.getWorkById(written.work.id))
        dao.repairWorkSearchIndex(version) { error("v5 must not repair again") }
        assertEquals(1, dao.workSearchRowCount())
        assertEquals(0, dao.countLibraryEntries())
    }

    @Test
    fun `version three projection repair restores parenthetical text and keeps progress identity`() = runBlocking {
        // FTS4 also indexes workId. Keep the parenthetical words after a subtitle
        // separator so the legacy key cannot satisfy the query by itself.
        val written = catalog().writeWorkEdition(
            "t1", "Обсерваторія: ніч (Коло 42)", "Орися Лугова", "Голос",
            "https://t1.example/observatory", language = "uk")
        val work = written.work
        val claims = dao.getWorkSourcesForWorkSync(work.id)
        val edition = dao.getEditionForWork(work.id)!!
        val book = com.slukhayka.audiobooks.data.db.AudiobookEntity(
            id = work.id, title = work.title, author = work.author, narrator = "Голос",
            description = "", coverDrawableRes = 0, genre = "", sourceUrl = claims.single().sourceUrl)
        dao.insertAudiobooks(listOf(book))
        val progress = com.slukhayka.audiobooks.data.db.PlaybackProgressEntity(
            editionId = edition.id, bookId = book.id, currentPositionSeconds = 123L,
            lastPausedAtEpochMs = 7000L)
        dao.savePlaybackProgress(progress)
        dao.deleteWorkSearchRows(work.id)
        dao.insertWorkSearchRow(work.id, "обсерваторія ніч", "орися лугова", "", "голос")
        assertEquals(1, dao.workSearchRowCount())
        assertFalse(work.id.contains("коло", ignoreCase = true))
        assertTrue(matchIds("Коло 42").isEmpty())
        var version = 3
        dao.repairWorkSearchIndex(version) { version = it }
        assertEquals(WORK_SEARCH_PROJECTION_VERSION, version)
        assertEquals(listOf(work.id), matchIds("Коло 42"))
        assertTrue(matchIds("Коло 43").isEmpty())
        assertEquals(work, dao.getWorkById(work.id))
        assertEquals(claims, dao.getWorkSourcesForWorkSync(work.id))
        assertEquals(edition, dao.getEditionById(edition.id))
        assertEquals(progress, dao.getPlaybackProgressSync(book.id))
        assertEquals(1, dao.workSearchRowCount())
        dao.repairWorkSearchIndex(version) { error("current projection must not rerun repair") }
        assertEquals(progress, dao.getPlaybackProgressSync(book.id))
    }

    @Test
    fun `cancelled projection repair never persists completion`() = runBlocking {
        var marked = false
        val cancelledDao = object : AudiobookDao by dao {
            override suspend fun repairWorkSearchPage(afterWorkId: String, limit: Int): List<String> {
                throw kotlinx.coroutines.CancellationException("interrupted repair")
            }
        }
        try {
            cancelledDao.repairWorkSearchIndex(0) { marked = true }
            org.junit.Assert.fail("Expected cancellation")
        } catch (_: kotlinx.coroutines.CancellationException) {
            assertEquals(false, marked)
        }
    }

    @Test
    fun `legacy projection repair adds secondary metadata without touching listener state`() = runBlocking {
        val write = catalog().writeWorkEdition(
            sourceId = "s1", title = "Сторожі: Світанок", author = "Автор",
            narrator = "Голос", sourceUrl = "https://s1.example/dawn",
            seriesIndex = 7
        )
        // Legacy identity lost the volume tail. A modern full-title key would
        // itself match «світанок» because FTS4 also indexes the workId column.
        val legacyWorkId = write.work.id
        val workId = MergeKey.catalogKeyFor(write.work.title, write.work.author, "Сторожі")
        val claims = dao.getWorkSourcesForWorkSync(legacyWorkId)
        assertEquals(1, claims.size)
        dao.upsertWork(write.work.copy(seriesTitle = "Сторожі"))
        assertEquals("metadata refresh must retain source links", claims, dao.getWorkSourcesForWorkSync(legacyWorkId))
        assertEquals(1, dao.countWorks())
        assertTrue(legacyWorkId != workId)
        val book = com.slukhayka.audiobooks.data.db.AudiobookEntity(
            id = "owned-dawn", title = write.work.title, author = "Автор", narrator = "Голос",
            description = "Експедиція перетинає полонину", coverDrawableRes = 0,
            genre = "Пригоди", sourceUrl = "https://s1.example/dawn"
        )
        dao.insertAudiobooks(listOf(book))
        assertEquals("inserting owned metadata must not create another Work", 1, dao.countWorks())
        org.junit.Assert.assertNull(dao.getWorkById(book.id))
        org.junit.Assert.assertNull(dao.getWorkById(workId))
        dao.upsertLibraryEntry(book.id, legacyWorkId, false, 1L, 0f)
        val entry = dao.libraryEntryById(book.id)!!
        val edition = com.slukhayka.audiobooks.data.db.EditionEntity(
            id = "owned-edition", workId = book.id, language = "uk", narrator = "Голос",
            totalChapters = 1, totalDurationSeconds = 300L, addedAt = 1L
        )
        val chapter = com.slukhayka.audiobooks.data.db.ChapterEntity(
            id = "owned-chapter", bookId = book.id, chapterIndex = 0,
            title = "Розділ", durationSeconds = 300L, editionId = edition.id
        )
        dao.insertEdition(edition)
        dao.insertChapters(listOf(chapter))
        // The synthetic host cannot identify source s1. Persist the owned
        // physical carrier so repair has exact Source × URL evidence.
        val source = com.slukhayka.audiobooks.data.db.SourceEntity(
            id = "owned-dawn-source", bookId = book.id, editionId = edition.id,
            type = "s1", url = book.sourceUrl
        )
        dao.insertSources(listOf(source))
        val progress = com.slukhayka.audiobooks.data.db.PlaybackProgressEntity(
            editionId = "owned-edition", bookId = book.id, currentChapterIndex = 0,
            currentPositionSeconds = 120L, lastListenedAt = 10L
        )
        val bookmark = com.slukhayka.audiobooks.data.db.BookmarkEntity(
            id = 987L, bookId = book.id, editionId = "owned-edition", chapterIndex = 0,
            chapterTitle = "Розділ", timestampSeconds = 100L, note = "Зберегти", createdAt = 1L
        )
        dao.savePlaybackProgress(progress)
        dao.insertBookmark(bookmark)
        dao.deleteWorkSearchRows(legacyWorkId)
        dao.insertWorkSearchRow(legacyWorkId, "сторожі", "автор", "сторожі", "голос")
        assertEquals(listOf(legacyWorkId), dao.workSearchDocuments(listOf(legacyWorkId, workId, book.id)).map { it.workId })
        assertTrue(matchIds("світанок").isEmpty())
        assertTrue(matchIds("пригоди").isEmpty())
        var version = 0
        dao.repairWorkSearchIndex(version) { version = it }
        assertEquals(WORK_SEARCH_PROJECTION_VERSION, version)
        assertEquals(entry.copy(workId = workId), dao.libraryEntryById(book.id))
        assertEquals(edition, dao.getEditionForWork(book.id))
        assertEquals(listOf(source), dao.getSourcesForBookSync(book.id))
        assertEquals(listOf(chapter), dao.getChaptersListForBook(book.id))
        assertEquals(1, dao.workSearchRowCount())
        assertTrue(dao.getWorkSourcesForWorkSync(legacyWorkId).isEmpty())
        assertEquals(listOf(workId), dao.getWorkSourcesForUrlsSync(listOf(book.sourceUrl)).map { it.workId })
        org.junit.Assert.assertNull(dao.getWorkById(book.id))
        for (query in listOf("світанок", "сторожі 7", "пригоди", "полонину")) {
            assertEquals(listOf(workId), matchIds(query))
        }
        assertEquals("Сторожі", dao.getWorkById(workId)?.seriesTitle)
        assertEquals(7, dao.getWorkById(workId)?.seriesIndex)
        assertEquals(progress, dao.getPlaybackProgressSync(book.id))
        assertEquals(bookmark, dao.getBookmarkById(bookmark.id))
        dao.updateBookDescription(book.id, "Мандрівка до обсерваторії")
        assertTrue(matchIds("полонину").isEmpty())
        assertEquals(listOf(workId), matchIds("обсерваторії"))
        dao.updateSeriesFields(book.id, "Сторожі", null, 8)
        assertTrue(matchIds("сторожі 7").isEmpty())
        assertEquals(listOf(workId), matchIds("сторожі 8"))
        var markedAgain = false
        dao.repairWorkSearchIndex(version) { markedAgain = true }
        assertEquals(false, markedAgain)
        assertEquals(1, dao.workSearchRowCount())
        assertEquals(listOf(workId), dao.getWorkSourcesForUrlsSync(listOf(book.sourceUrl)).map { it.workId })
        assertEquals(progress, dao.getPlaybackProgressSync(book.id))
        assertEquals(bookmark, dao.getBookmarkById(bookmark.id))
    }

    @Test
    fun `catalog write indexes title author series and narrator`() = runBlocking {
        catalog().writeWorkEdition(
            sourceId = "s1",
            title = "Кобзар (вибране)",
            author = "Тарас Шевченко",
            narrator = "Іван Начитувач",
            sourceUrl = "https://s1.example/kobzar",
            seriesTitle = "Класика",
            language = "uk"
        )

        assertTrue(matchIds("кобз").isNotEmpty())
        assertTrue(matchIds("шевч").isNotEmpty())
        assertTrue(matchIds("класи").isNotEmpty())
        assertTrue(matchIds("начит").isNotEmpty())
        assertTrue(matchIds("неіснуюче").isEmpty())
    }

    @Test
    fun `work without identity never materializes in the index`() = runBlocking {
        catalog().writeWorkEdition(
            sourceId = "s1",
            title = "Без автора",
            author = "",
            narrator = "",
            sourceUrl = "https://s1.example/no-author"
        )

        assertTrue(matchIds("без").isEmpty())
        assertEquals(0, dao.workSearchRowCount())
    }

    @Test
    fun `repeated enumeration rewrites the same row`() = runBlocking {
        val catalog = catalog()
        repeat(2) {
            catalog.writeWorkEdition(
                sourceId = "s1",
                title = "Кобзар",
                author = "Тарас Шевченко",
                narrator = "",
                sourceUrl = "https://s1.example/kobzar"
            )
        }
        catalog.writeWorkEdition(
            sourceId = "s2",
            title = "Кобзар",
            author = "Тарас Шевченко",
            narrator = "",
            sourceUrl = "https://s2.example/kobzar"
        )

        assertEquals(1, dao.workSearchRowCount())
        assertEquals(1, matchIds("кобзар").size)
    }

    @Test
    fun `backfill door refills missing rows and replays cleanly`() = runBlocking {
        catalog().writeWorkEdition(
            sourceId = "s1",
            title = "Кобзар",
            author = "Тарас Шевченко",
            narrator = "",
            sourceUrl = "https://s1.example/kobzar"
        )
        val workId = matchIds("кобзар").single()
        dao.deleteWorkSearchRows(workId)
        assertEquals(0, dao.workSearchRowCount())

        assertEquals(1, dao.ensureWorkSearchBackfilled())
        assertEquals(workId, matchIds("кобзар").single())
        assertEquals(0, dao.ensureWorkSearchBackfilled())
    }

    /**
     * #1002 — the index door itself refuses scam, not just the enumeration
     * doors above it. A scam-only Work carries a perfectly mergeable identity
     * (the 4read enumeration created real `works` rows), so without the guard
     * on [AudiobookDao.refreshWorkSearchIndex] it lands a `works_fts` row and
     * becomes MATCHable; today only the callers keep it out.
     *
     * The honest Work written alongside it is the guard's selectivity control:
     * a blanket refusal would fail this test from the other side.
     */
    @Test
    fun `removing source claims immediately updates search and preserves listener state`() = runBlocking {
        for (door in listOf("claim", "url", "sourceTypes", "work")) {
            val title = "Сад видалення $door"
            val first = catalog().writeWorkEdition("t1", title, "Орися Лугова", "Голос",
                "https://t1.example/$door", language = "uk")
            catalog().writeWorkEdition("t2", title, "Орися Лугова", "Голос",
                "https://t2.example/$door", language = "uk")
            val workId = first.work.id
            val edition = dao.getEditionForWork(workId)!!
            val book = com.slukhayka.audiobooks.data.db.AudiobookEntity(
                id = workId, title = title, author = "Орися Лугова", narrator = "Голос",
                description = "", coverDrawableRes = 0, genre = "", sourceUrl = "https://t1.example/$door")
            dao.insertAudiobooks(listOf(book))
            val progress = com.slukhayka.audiobooks.data.db.PlaybackProgressEntity(
                editionId = edition.id, bookId = workId, currentPositionSeconds = 73L,
                lastPausedAtEpochMs = 9000L, preferredSpeed = 1.5f)
            val bookmark = com.slukhayka.audiobooks.data.db.BookmarkEntity(
                id = 2000L + listOf("claim", "url", "sourceTypes", "work").indexOf(door),
                bookId = workId, editionId = edition.id, chapterIndex = 0,
                chapterTitle = "Розділ", timestampSeconds = 70L, note = "Локальна нотатка", createdAt = 1L)
            dao.savePlaybackProgress(progress)
            dao.insertBookmark(bookmark)
            val claims = dao.getWorkSourcesForWorkSync(workId).associateBy { it.sourceId }
            assertEquals(door, listOf(workId), matchIds(title))
            suspend fun remove(sourceId: String) {
                val claim = claims.getValue(sourceId)
                when (door) {
                    "claim" -> dao.deleteWorkSourceClaim(claim.id)
                    "url" -> dao.deleteWorkSourceForUrl(workId, claim.sourceUrl)
                    "sourceTypes" -> dao.deleteWorkSourcesBySourceIds(listOf(sourceId))
                    "work" -> dao.deleteWorkSourcesForWork(workId)
                }
            }
            remove("t1")
            if (door != "work") {
                assertEquals("$door must retain sibling discoverability", listOf(workId), matchIds(title))
                assertEquals(listOf(claims.getValue("t2")), dao.getWorkSourcesForWorkSync(workId))
                remove("t2")
            }
            assertTrue("$door must purge stale FTS without explicit refresh or repair", matchIds(title).isEmpty())
            assertTrue(dao.workSearchDocuments(listOf(workId)).isEmpty())
            assertTrue(dao.getWorkSourcesForWorkSync(workId).isEmpty())
            assertEquals(first.work, dao.getWorkById(workId))
            assertEquals(edition, dao.getEditionById(edition.id))
            assertEquals(progress, dao.getPlaybackProgressSync(workId))
            assertEquals(bookmark, dao.getBookmarkById(bookmark.id))
        }
    }

    @Test
    fun `bulk removal crosses page boundary and excludes works with only blocked sources left`() = runBlocking {
        val catalog = catalog()
        repeat(101) { index ->
            catalog.writeWorkEdition("gone", "Сузір’я $index", "Автор", "", "https://gone.example/$index")
        }
        catalog.writeWorkEdition("4read", "Сузір’я 0", "Автор", "", "https://4read.org/0")
        val kept = catalog.writeWorkEdition("keep", "Сузір’я 9", "Автор", "", "https://keep.example/9")
        assertEquals(101, dao.workSearchRowCount())
        dao.deleteWorkSourcesBySourceIds(listOf("gone"))
        assertEquals(1, dao.workSearchRowCount())
        assertEquals(listOf(kept.work.id), matchIds("Сузір’я"))
        assertTrue(dao.workIdsForSourceTypesPage(listOf("gone"), "", 1).isEmpty())
    }

    @Test
    fun `scam-only work never reaches works_fts through any write door`() = runBlocking {
        val catalog = catalog()
        catalog.writeWorkEdition(
            sourceId = "s1",
            title = "Кобзар",
            author = "Тарас Шевченко",
            narrator = "",
            sourceUrl = "https://s1.example/kobzar"
        )
        // The same merge-on-write door a real enumeration uses — 4read is a
        // registered scam source, so its Work must never reach the index.
        catalog.writeWorkEdition(
            sourceId = "4read",
            title = "Кобза",
            author = "Скам Автор",
            narrator = "",
            sourceUrl = "https://4read.org/scam"
        )

        val honestKey = MergeKey.keyFor("Кобзар", "Тарас Шевченко")
        val scamKey = MergeKey.keyFor("Кобза", "Скам Автор")
        assertTrue("4read must be a registered scam source", SourceRegistry.isScam("4read"))

        // Red without the door guard: the scam Work is mergeable, so the write
        // door indexes it — 2 rows here instead of 1.
        assertEquals("works_fts holds only the honest Work", 1, dao.workSearchRowCount())
        val matched = matchIds("кобза")
        assertTrue("scam Work must never be MATCHable: $matched", scamKey !in matched)
        assertTrue("the honest Work stays indexed: $matched", honestKey in matched)

        // Nor does an explicit refresh of the scam identity resurrect it...
        dao.refreshWorkSearchIndex(scamKey)
        assertEquals(1, dao.workSearchRowCount())

        // ...nor the backfill door, which walks every mergeable Work missing
        // from the index — a scam-only Work is always "missing" (that is the
        // point), so this is the door a new path would come through.
        dao.ensureWorkSearchBackfilled()
        assertEquals(1, dao.workSearchRowCount())
        assertTrue("backfill must not resurrect the scam Work", scamKey !in matchIds("кобза"))
        assertTrue("the honest Work survives the backfill", honestKey in matchIds("кобза"))
    }
}
