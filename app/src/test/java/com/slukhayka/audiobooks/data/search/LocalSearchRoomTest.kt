package com.slukhayka.audiobooks.data.search

import android.content.Context
import androidx.room.Room
import androidx.room.withTransaction
import androidx.test.core.app.ApplicationProvider
import com.slukhayka.audiobooks.data.catalog.SourceCatalog
import com.slukhayka.audiobooks.data.db.AudiobookDao
import com.slukhayka.audiobooks.data.db.AudiobookDatabase
import com.slukhayka.audiobooks.data.db.TombstoneEntity
import com.slukhayka.audiobooks.data.imports.LibraryImport
import com.slukhayka.audiobooks.data.metadata.CoverOverrideStore
import com.slukhayka.audiobooks.data.merge.MergeKey
import com.slukhayka.audiobooks.data.source.SourceAdapter
import com.slukhayka.audiobooks.data.source.SourceBook
import com.slukhayka.audiobooks.data.source.SourceBookDetail
import com.slukhayka.audiobooks.data.source.visibleInContentLanguages
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog

/**
 * #1119 — the local index is an immediate preview, never a reason to skip
 * sources. Every query gathers live hits and fills the guarded mirror gap.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class LocalSearchRoomTest {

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

    private class LiveAdapter(
        override val sourceId: String,
        private val books: List<SourceBook>
    ) : SourceAdapter {
        override val contentLanguage: String = "uk"
        override suspend fun search(query: String): List<SourceBook> =
            books.filter { it.title.contains(query, ignoreCase = true) || it.author.contains(query, ignoreCase = true) }
        override suspend fun fetchBookPage(url: String): SourceBookDetail =
            SourceBookDetail("", "", url = url, chapters = emptyList())
        override suspend fun fetchNew(limit: Int): List<SourceBook> = emptyList()
        override suspend fun fetchCatalog(limit: Int): List<SourceBook> = emptyList()
    }

    private fun catalog(
        vararg adapters: SourceAdapter,
        selection: Set<String> = emptySet(),
        sessionAlive: (String) -> Boolean = { false },
        refused: Set<String> = emptySet(),
        searchCache: SearchCache? = null
    ) = SourceCatalog(
        dao,
        adapters.toList(),
        LibraryImport(dao, context, adapters.toList()),
        contentLanguageSelection = MutableStateFlow(selection),
        sourceAudioRefusal = MutableStateFlow(refused),
        sessionAlive = sessionAlive,
        searchCache = searchCache
    )

    private fun write(
        sourceId: String,
        title: String,
        author: String,
        url: String,
        language: String = "uk",
        narrator: String = ""
    ) = runBlocking {
        catalog().writeWorkEdition(
            sourceId = sourceId,
            title = title,
            author = author,
            narrator = narrator,
            sourceUrl = url,
            language = language
        )
    }

    private fun book(title: String, author: String, url: String, sourceId: String = "t1") =
        SourceBook(title = title, author = author, url = url, sourceId = sourceId, language = "uk")

    @Test
    fun `invented parenthesized title fragments retain words and exact numbers`() = runBlocking {
        write("t1", "Обсерваторія (Коло 42)", "Орися Лугова", "https://t1.example/observatory")
        write("t1", "Ліхтар (Спогади мандрівниці)", "Данило Степовий", "https://t1.example/lantern")
        val repo = catalog()
        for (query in listOf("Обсерваторія", "Коло 42", "Обсерваторія Коло 42", "Обсерваторія (Коло 42)")) {
            assertEquals(query, listOf("https://t1.example/observatory"), repo.searchAllSources(query).flatMap { it.sources }.map { it.url })
        }
        for (query in listOf("Ліхтар (Спога", "Спогади мандрівниці", "Ліхтар Спогади", "мандрівниці")) {
            assertEquals(query, listOf("https://t1.example/lantern"), repo.searchAllSources(query).flatMap { it.sources }.map { it.url })
        }
        for (query in listOf("Обсерваторія Коло 43", "Обсерваторія Коло 420", "Ліхтар Спогади мореплавця")) {
            assertTrue(query, repo.searchAllSources(query).isEmpty())
        }
    }

    @Test
    fun `candidate window validates the eleventh token and never corrects numbers`() = runBlocking {
        val prefix = "Перша друга третя четверта п’ята шоста сьома восьма дев’ята десята"
        val repo = catalog()
        listOf("$prefix вогонь", "$prefix крига", "Рік 2030").forEachIndexed { index, name ->
            write("t1", name, "Автор", "https://t1.example/tail/$index")
        }
        assertEquals(listOf("$prefix крига"), repo.searchAllSources("$prefix крига").map { it.title })
        assertTrue(repo.searchAllSources("Рік 2031").isEmpty())
        assertEquals("Рік 2030", repo.searchAllSources("Рік 2030").single().title)
    }

    @Test
    fun `sparse volume outside local fifty retains identity with batched reads`() = runBlocking {
        val sparse = listOf("Обрії: Вітер", "Обрії: Дощ").mapIndexed { i, title ->
            book(title, "Автор", "https://t1.example/volume/$i").copy(genre = "Пригоди")
        }
        var sourceCalls = 0
        val adapter = object : SourceAdapter by LiveAdapter("t1", sparse) {
            override suspend fun search(query: String): List<SourceBook> {
                sourceCalls++
                return sparse
            }
        }
        var identityReads = 0
        var tombstoneReads = 0
        val trackedDao = object : AudiobookDao by dao {
            override suspend fun catalogIdentityWorks(ids: List<String>) = dao.catalogIdentityWorks(ids).also { identityReads++ }
            override suspend fun catalogIdentityTombstones(ids: List<String>) = dao.catalogIdentityTombstones(ids).also { tombstoneReads++ }
        }
        val repository = SourceCatalog(trackedDao, listOf(adapter), LibraryImport(trackedDao, context, listOf(adapter)))
        repeat(50) { i ->
            repository.writeWorkEdition("t1", "Акт $i", "Автор", "", "https://t1.example/filler/$i", language = "uk")
        }
        sparse.forEachIndexed { index, row ->
            repository.writeWorkEdition("t1", row.title, row.author, "", row.url,
                seriesTitle = "Обрії", seriesIndex = index + 1, language = "uk")
        }
        repeat(2) {
            val updates = mutableListOf<GlobalSearchUpdate>()
            val hits = repository.searchAllSources("Автор", onUpdate = { updates += it })
            assertEquals(50, updates.first().results.size)
            assertTrue(updates.first().results.none { it.title.startsWith("Обрії:") })
            val volumes = hits.filter { it.title.startsWith("Обрії:") }
            assertEquals(2, volumes.size)
            assertTrue(volumes.all { it.seriesTitle == "Обрії" })
            assertEquals(sparse.map { MergeKey.catalogKeyFor(it.title, it.author, "Обрії") }.toSet(), volumes.map { it.mergeKey }.toSet())
            assertNull(dao.findWorkByMergeKey(MergeKey.keyFor(sparse.first().title, "Автор")))
            assertEquals(2, dao.getWorkSourcesForUrlsSync(sparse.map { it.url }).size)
        }
        assertEquals(2, sourceCalls)
        assertEquals("one bulk identity read per response", 2, identityReads)
        assertEquals("one bulk tombstone read per response", 2, tombstoneReads)
    }

    @Test
    fun `sparse response cannot recreate a tombstoned volume under its legacy key`() = runBlocking {
        val sparse = book("Обрії: Вітер", "Автор", "https://t1.example/hidden")
        val repository = catalog(LiveAdapter("t1", listOf(sparse)))
        val work = repository.writeWorkEdition("t1", sparse.title, sparse.author, "", sparse.url,
            seriesTitle = "Обрії", language = "uk").work
        dao.insertTombstone(TombstoneEntity(bookId = work.id))
        assertTrue(repository.searchAllSources("Обрії").isEmpty())
        assertNull(dao.findWorkByMergeKey(MergeKey.keyFor(sparse.title, sparse.author)))
        assertEquals(listOf(work.id), dao.getWorkSourcesForUrlsSync(listOf(sparse.url)).map { it.workId })
    }

    @Test
    fun `sparse live card does not inherit session bound series without a session`() = runBlocking {
        val sparse = book("Обрії: Вітер", "Автор", "https://sluhay.com/volume", "sluhay")
        val repository = catalog(LiveAdapter("sluhay", listOf(sparse)))
        repository.writeWorkEdition("sluhay", sparse.title, sparse.author, "", sparse.url,
            seriesTitle = "Обрії", language = "uk")
        val updates = mutableListOf<GlobalSearchUpdate>()
        val hits = repository.searchAllSources("Обрії", onUpdate = { updates += it })
        assertTrue(updates.first().results.isEmpty())
        assertTrue(hits.all { it.seriesTitle.isBlank() })
    }

    @Test
    fun `sparse live response preserves each volume through repeated gap fill`() = runBlocking {
        val books = listOf("Обрії: Вітер", "Обрії: Дощ").mapIndexed { i, title ->
            book(title, "Автор", "https://t1.example/volume/$i").copy(genre = "Пригоди")
        }
        val repo = catalog(LiveAdapter("t1", books))
        books.forEach { repo.writeWorkEdition("t1", it.title, it.author, "", it.url,
            seriesTitle = "Обрії", language = "uk") }
        repeat(2) {
            val hits = repo.searchAllSources("Обрії")
            assertEquals(2, hits.size)
            assertEquals(books.map { it.title }.toSet(), hits.map { it.title }.toSet())
            assertEquals(2, dao.getWorkSourcesForUrlsSync(books.map { it.url }).size)
        }
    }

    @Test
    fun `Latin transliteration reaches real indexed Ukrainian metadata offline`() = runBlocking {
        write("t1", "Кобзар", "Тарас Шевченко", "https://t1.example/uk",
            narrator = "Іван Начитувач")
        write("t1", "Shevchenko", "English Author", "https://t1.example/latin")
        write("t1", "Лісова пісня", "Леся Українка", "https://t1.example/lisova")
        val repository = catalog()
        assertEquals(listOf("Shevchenko", "Кобзар"), repository.searchAllSources("shevchenko").map { it.title })
        assertEquals(listOf("Кобзар"), repository.searchAllSources("kobzar shevch").map { it.title })
        assertEquals(listOf("Кобзар"), repository.searchAllSources("nachytuvach").map { it.title })
        assertEquals(listOf("Лісова пісня"), repository.searchAllSources("lisova").map { it.title })
        assertEquals(listOf("Shevchenko"), repository.searchAllSources("shevchnko").map { it.title })
        assertEquals(listOf("Лісова пісня"), repository.searchAllSources("ukrainka").map { it.title })
        assertTrue(repository.searchAllSources("lis").isEmpty())
    }

    @Test
    fun `direct and transliterated matches rank above unrelated live results`() = runBlocking {
        write("t1", "Кобзар", "Тарас Шевченко", "https://t1.example/uk")
        write("t1", "Shevchenko", "English Author", "https://t1.example/latin")
        val live = object : SourceAdapter by LiveAdapter("t1", emptyList()) {
            override suspend fun search(query: String): List<SourceBook> =
                listOf(book("Абетка", "Інший автор", "https://t1.example/unrelated"))
        }

        val cards = catalog(live).searchAllSources("shevchenko")

        assertEquals(listOf("Shevchenko", "Кобзар", "Абетка"), cards.map { it.title })
    }

    @Test
    fun `three local matches cannot hide books from any live source`() = runBlocking {
        write("t1", "Кобзар", "Тарас Шевченко", "https://t1.example/kobzar")
        write("t2", "Кобза", "Автор А", "https://t2.example/kobza")
        write("t3", "Кобзареві думи", "Автор Б", "https://t3.example/dumy")
        write("t1", "Лісова пісня", "Леся Українка", "https://t1.example/lisova")

        val cards = catalog(
            LiveAdapter("t1", listOf(book("Кобзарик", "Автор В", "https://t1.example/new"))),
            LiveAdapter("t2", listOf(book("Кобзареві шляхи", "Автор Г", "https://t2.example/new", "t2")))
        ).searchAllSources("кобз")

        assertEquals(
            setOf("Кобзар", "Кобза", "Кобзареві думи", "Кобзарик", "Кобзареві шляхи"),
            cards.map { it.title }.toSet()
        )
    }

    @Test
    fun `exact title ranks first`() = runBlocking {
        write("t1", "Великий кобзар", "Автор А", "https://t1.example/v")
        write("t1", "Кобзар", "Тарас Шевченко", "https://t1.example/k")
        write("t1", "Кобзареві шляхи", "Автор Б", "https://t1.example/s")

        val cards = catalog(LiveAdapter("t1", emptyList())).searchAllSources("кобзар")

        assertEquals("Кобзар", cards.first().title)
    }

    @Test
    fun `thin local answer keeps rows while live fills the gap`() = runBlocking {
        write("t1", "Кобзар", "Тарас Шевченко", "https://t1.example/kobzar")
        val live = listOf(
            book("Кобза", "Автор А", "https://t1.example/kobza"),
            book("Кобзареві думи", "Автор Б", "https://t1.example/dumy")
        )

        val cards = catalog(LiveAdapter("t1", live)).searchAllSources("кобз")

        assertEquals(3, cards.size)
        // The gap-fill mirrored the live hits: the index grew behind the call.
        assertEquals(3, dao.workSearchRowCount())
    }

    @Test
    fun `mirrored live hits remain available offline on the next query`() = runBlocking {
        val live = listOf(
            book("Кобзар", "Тарас Шевченко", "https://t1.example/kobzar"),
            book("Кобза", "Автор А", "https://t1.example/kobza"),
            book("Кобзареві думи", "Автор Б", "https://t1.example/dumy")
        )
        val first = catalog(LiveAdapter("t1", live)).searchAllSources("кобз")
        assertEquals(3, first.size)

        val second = catalog(LiveAdapter("t1", emptyList())).searchAllSources("кобз")
        assertEquals(3, second.size)
    }

    @Test
    fun `tombstoned live hit shows but never persists`() = runBlocking {
        val key = MergeKey.keyFor("Томбстоун", "Автор Т")
        dao.insertTombstone(TombstoneEntity(bookId = key))
        val live = listOf(book("Томбстоун", "Автор Т", "https://t1.example/tomb"))

        val cards = catalog(LiveAdapter("t1", live)).searchAllSources("томб")

        // Ephemeral search still shows the card — only the mirror write is barred.
        assertEquals(1, cards.size)
        assertNull(dao.findWorkByMergeKey(key))
        assertTrue(dao.matchWorkSearch(SearchIndexNormalize.matchQuery("томб")!!, 50).isEmpty())
    }

    @Test
    fun `local card carries the agreed rendition language through the filter`() = runBlocking {
        write("t1", "Oxford Tales", "Author E", "https://t1.example/ox", language = "en")
        write("t1", "Oxford Echoes", "Author F", "https://t1.example/ox2", language = "en")
        write("t1", "Oxford Nights", "Author G", "https://t1.example/ox3", language = "en")

        val unfiltered = catalog(LiveAdapter("t1", emptyList())).searchAllSources("oxford")
        assertEquals(3, unfiltered.size)
        assertTrue(unfiltered.all { it.language == "en" })

        // The uk selection hides all en cards in both the preview and the
        // settled answer. The empty live leg adds no visible book.
        val ukOnly = catalog(LiveAdapter("t1", emptyList()), selection = setOf("uk"))
            .searchAllSources("oxford")
        assertTrue(ukOnly.isEmpty())
    }

    @Test
    fun `hidden-language local rows stay hidden while live fills the gap`() = runBlocking {
        // The uk-only listener sees none of these three indexed en Works;
        // the live answer supplies the only visible match.
        write("t1", "Oxford Tales", "Author E", "https://t1.example/ox", language = "en")
        write("t1", "Oxford Echoes", "Author F", "https://t1.example/ox2", language = "en")
        write("t1", "Oxford Nights", "Author G", "https://t1.example/ox3", language = "en")
        val live = listOf(book("Oxford Ukrainian", "Автор У", "https://t1.example/ox-uk"))

        val cards = catalog(LiveAdapter("t1", live), selection = setOf("uk"))
            .searchAllSources("oxford")

        assertEquals(1, cards.size)
        assertEquals("Oxford Ukrainian", cards.single().title)
        assertTrue(cards.single().sources.all { it.language == "uk" })
        // The live hit mirrored into the index, so the next uk query answers
        // in the first local preview of the next query.
        val mirrored = dao.matchWorkSearch(SearchIndexNormalize.matchQuery("oxford")!!, 50)
        assertTrue(mirrored.contains(MergeKey.keyFor("Oxford Ukrainian", "Автор У")))
    }

    @Test
    fun `language-visible local matches survive an empty live answer`() = runBlocking {
        write("t1", "Кобзар", "Тарас Шевченко", "https://t1.example/kobzar", language = "uk")
        write("t2", "Кобза", "Автор А", "https://t2.example/kobza", language = "uk")
        write("t3", "Кобзареві думи", "Автор Б", "https://t3.example/dumy", language = "uk")

        val cards = catalog(LiveAdapter("t1", emptyList()), LiveAdapter("t2", emptyList()), selection = setOf("uk"))
            .searchAllSources("кобз")

        assertEquals(3, cards.size)
    }

    @Test
    fun `tombstoned work never resurfaces through the index`() = runBlocking {
        write("t1", "Кобзар", "Тарас Шевченко", "https://t1.example/kobzar")
        write("t2", "Кобза", "Автор А", "https://t2.example/kobza")
        write("t3", "Кобзареві думи", "Автор Б", "https://t3.example/dumy")
        write("t4", "Кобзарик", "Автор В", "https://t4.example/kobzaryk")
        val tombstonedId = MergeKey.keyFor("Кобза", "Автор А")
        dao.insertTombstone(TombstoneEntity(bookId = tombstonedId))

        val cards = catalog(LiveAdapter("t1", emptyList()), LiveAdapter("t2", emptyList())).searchAllSources("кобз")

        assertEquals(3, cards.size)
        assertTrue(cards.none { it.mergeKey == tombstonedId })

        // The write door purges the row on the next refresh — no accumulation.
        dao.refreshWorkSearchIndex(tombstonedId)
        assertEquals(3, dao.workSearchRowCount())
    }

    @Test
    fun `scam rows never surface`() = runBlocking {
        write("t1", "Кобза", "Автор А", "https://t1.example/kobza")
        write("t2", "Кобзареві думи", "Автор Б", "https://t2.example/dumy")
        write("t3", "Кобзарик", "Автор В", "https://t3.example/kobzaryk")
        write("4read", "Кобза", "Скам Автор", "https://4read.org/scam")

        val cards = catalog(LiveAdapter("t1", emptyList())).searchAllSources("кобз")

        assertEquals(3, cards.size)
        assertTrue(cards.flatMap { it.sources }.none { it.sourceId == "4read" })
    }

    @Test
    fun `browser row needs a live session`() = runBlocking {
        write("sluhay", "Кобзар", "Тарас Шевченко", "https://sluhay.com/kobzar")
        write("t1", "Кобза", "Автор А", "https://t1.example/kobza")
        write("t2", "Кобзареві думи", "Автор Б", "https://t2.example/dumy")

        // No session: the session-backed row is skipped in the local preview.
        // The live leg adds no usable data in this fixture.
        val noSession = catalog(LiveAdapter("t1", emptyList())).searchAllSources("кобз")
        assertEquals(2, noSession.size)
        assertTrue(noSession.flatMap { it.sources }.none { it.sourceId == "sluhay" })

        // A live first-party session makes the same local row usable.
        val withSession = catalog(LiveAdapter("t1", emptyList()), sessionAlive = { true }).searchAllSources("кобз")
        assertEquals(3, withSession.size)
        assertTrue(withSession.flatMap { it.sources }.any { it.sourceId == "sluhay" })
    }

    @Test
    fun `refused source still surfaces metadata like the live leg`() = runBlocking {
        write("t1", "Кобзар", "Тарас Шевченко", "https://t1.example/kobzar")
        write("t1", "Кобза", "Автор А", "https://t1.example/kobza")
        write("t1", "Кобзареві думи", "Автор Б", "https://t1.example/dumy")

        // ADR-0037: refusal gates playable pairing, never metadata — the
        // local leg shows the same cards the live leg shows; Play filters.
        val cards = catalog(LiveAdapter("t1", emptyList()), refused = setOf("t1")).searchAllSources("кобз")

        assertEquals(3, cards.size)
    }

    @Test
    fun `local preview arrives before a slow source and is then supplemented`() = runBlocking {
        write("t1", "Кобзар", "Тарас Шевченко", "https://t1.example/kobzar")
        val preview = CompletableDeferred<GlobalSearchUpdate>()
        val release = CompletableDeferred<Unit>()
        val delayed = object : SourceAdapter by LiveAdapter("t1", emptyList()) {
            override suspend fun search(query: String): List<SourceBook> {
                release.await()
                return listOf(book("Кобза", "Автор А", "https://t1.example/new"))
            }
        }
        val updates = mutableListOf<GlobalSearchUpdate>()
        val job = async {
            catalog(delayed).searchAllSources("кобз") {
                updates += it
                if (it.isSearchingSources) preview.complete(it)
            }
        }
        try {
            val first = withTimeout(10_000) { preview.await() }
            assertEquals(listOf("Кобзар"), first.results.map { it.title })
            assertTrue(first.isSearchingSources)
            assertTrue(!job.isCompleted)
        } finally {
            release.complete(Unit)
        }
        val final = job.await()
        assertEquals(setOf("Кобзар", "Кобза"), final.map { it.title }.toSet())
        assertEquals(final, updates.last().results)
        assertTrue(!updates.last().isSearchingSources)
    }

    @Test
    fun `search fills author catalogue even after three local matches`() = runBlocking {
        write("t1", "Воно", "Стівен Кінг", "https://t1.example/it")
        write("t1", "Сяйво", "Стівен Кінг", "https://t1.example/shining")
        write("t1", "Керрі", "Стівен Кінг", "https://t1.example/carrie")
        val repository = catalog(LiveAdapter("t1", listOf(
            book("Мізері", "Стівен Кінг", "https://t1.example/misery"),
            book("Зелена миля", "Стівен Кінг", "https://t1.example/mile")
        )))

        repository.searchAllSources("кінг")

        val author = repository.searchAuthors("кінг").single()
        assertEquals(5, author.workCount)
        assertEquals(setOf("Воно", "Сяйво", "Керрі", "Мізері", "Зелена миля"),
            repository.authorWorks(author.id).map { it.title }.toSet())
    }

    @Test
    fun `source failure keeps local and successful source results with a partial verdict`() = runBlocking {
        write("t1", "Кобзар", "Тарас Шевченко", "https://t1.example/kobzar")
        val failed = object : SourceAdapter by LiveAdapter("t2", emptyList()) {
            override suspend fun search(query: String): List<SourceBook> = error("offline")
        }
        val updates = mutableListOf<GlobalSearchUpdate>()
        val results = catalog(failed, LiveAdapter("t1", listOf(
            book("Кобза", "Автор А", "https://t1.example/new")
        ))).searchAllSources("кобз") { updates += it }

        assertEquals(setOf("Кобзар", "Кобза"), results.map { it.title }.toSet())
        assertTrue(updates.last().hasSourceFailures)
        assertTrue(!updates.last().isSearchingSources)
    }

    @Test
    fun `failed feed fallback is not reported as a successful empty search`() = runBlocking {
        val failed = object : SourceAdapter by LiveAdapter("t1", emptyList()) {
            override val supportsSearch: Boolean = false
            override suspend fun fetchNew(limit: Int): List<SourceBook> = error("offline feed")
        }
        val updates = mutableListOf<GlobalSearchUpdate>()
        catalog(failed).searchAllSources("кінг") { updates += it }

        assertTrue(updates.last().results.isEmpty())
        assertTrue(updates.last().hasSourceFailures)
    }

    @Test
    fun `failed feed enrichment keeps the card but reports partial source results`() = runBlocking {
        val feedBook = book("Кобзар", "", "https://t1.example/kobzar")
        val failed = object : SourceAdapter by LiveAdapter("t1", emptyList()) {
            override val supportsSearch: Boolean = false
            override suspend fun fetchNew(limit: Int): List<SourceBook> = listOf(feedBook)
            override suspend fun fetchBookPage(url: String): SourceBookDetail = error("offline detail")
        }
        val updates = mutableListOf<GlobalSearchUpdate>()
        val results = catalog(failed).searchAllSources("кобзар") { updates += it }

        assertEquals(listOf("Кобзар"), results.map { it.title })
        assertTrue(updates.last().hasSourceFailures)
        assertTrue(!updates.last().isSearchingSources)
    }

    @Test
    fun `empty replies refilter the original cards and still report failures`() = runBlocking {
        write("t1", "Кобзар", "Тарас Шевченко", "https://t1.example/kobzar")
        val selection = MutableStateFlow(setOf("uk"))
        val failed = object : SourceAdapter by LiveAdapter("t2", emptyList()) {
            override suspend fun search(query: String): List<SourceBook> = error("offline")
        }
        val adapters = listOf(LiveAdapter("t1", emptyList()), failed)
        val repository = SourceCatalog(dao, adapters, LibraryImport(dao, context, adapters),
            contentLanguageSelection = selection)
        val updates = mutableListOf<GlobalSearchUpdate>()
        val settled = repository.searchAllSources("кобзар") { update ->
            updates += update
            selection.value = if (updates.size == 1) setOf("en") else setOf("uk")
        }

        assertEquals(listOf(1, 0, 1, 1), updates.map { it.results.size })
        assertEquals(listOf(true, true, true, false), updates.map { it.isSearchingSources })
        assertTrue(updates.takeLast(2).all { it.hasSourceFailures })
        assertEquals(updates.first().results, updates[2].results)
        assertEquals(updates.last().results, settled)
    }

    @Test
    fun `empty reply keeps live duplicates merged and settlement uses adapter order`() = runBlocking {
        val fastShown = CompletableDeferred<Unit>()
        val emptyShown = CompletableDeferred<Unit>()
        val slow = object : SourceAdapter by LiveAdapter("t1", emptyList()) {
            override suspend fun search(query: String): List<SourceBook> {
                emptyShown.await()
                return listOf(book("Кобзар", "Тарас Шевченко", "https://t1.example/book").copy(narrator = "Перший"))
            }
        }
        val empty = object : SourceAdapter by LiveAdapter("t3", emptyList()) {
            override suspend fun search(query: String): List<SourceBook> {
                fastShown.await()
                return emptyList()
            }
        }
        val hit = book("Кобзар", "Тарас Шевченко", "https://t2.example/book", "t2").copy(narrator = "Другий")
        val updates = mutableListOf<GlobalSearchUpdate>()
        val settled = withTimeout(10_000) {
            catalog(slow, LiveAdapter("t2", listOf(hit, hit)), empty).searchAllSources("кобзар") { update ->
                updates += update
                if (updates.size == 2) fastShown.complete(Unit)
                if (updates.size == 3) emptyShown.complete(Unit)
            }
        }

        assertEquals(listOf(0, 1, 1, 2, 2), updates.map { it.results.singleOrNull()?.sources?.size ?: 0 })
        assertEquals(updates[1].results, updates[2].results)
        assertEquals("Другий", updates[3].results.single().narrator)
        assertEquals("Перший", settled.single().narrator)
        assertEquals(settled, updates.last().results)
    }

    @Test
    fun `cancelled search cannot publish or mirror a late source answer`() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val delayed = object : SourceAdapter by LiveAdapter("t1", emptyList()) {
            override suspend fun search(query: String): List<SourceBook> = withContext(NonCancellable) {
                started.complete(Unit)
                release.await()
                listOf(book("Кобзар", "Тарас Шевченко", "https://t1.example/late"))
            }
        }
        val updates = mutableListOf<GlobalSearchUpdate>()
        val repository = catalog(delayed)
        val job = async { repository.searchAllSources("кобз") { updates += it } }
        try {
            withTimeout(10_000) { started.await() }
            job.cancel()
        } finally {
            release.complete(Unit)
        }
        job.join()
        assertEquals(1, updates.size)
        assertTrue(updates.single().isSearchingSources)
        assertTrue(repository.searchAuthors("шевченко").isEmpty())
    }


    @Test
    fun `local preview respects a pinned cover before sources settle`() = runBlocking {
        assertPreviewCover("https://mine.example/cover.jpg")
    }

    @Test
    fun `local preview respects pinned absence rather than restoring a source cover`() = runBlocking {
        assertPreviewCover(null)
    }

    private suspend fun assertPreviewCover(pinnedCover: String?) {
        val live = book("Кобзар", "Тарас Шевченко", "https://t1.example/kobzar")
            .copy(coverImageUrl = "https://source.example/live-cover.jpg")
        val repository = catalog(LiveAdapter("t1", listOf(live)))
        val written = repository.writeWorkEdition(
            sourceId = "t1", title = "Кобзар", author = "Тарас Шевченко", narrator = "",
            sourceUrl = "https://t1.example/kobzar",
            coverImageUrl = "https://source.example/cover.jpg", language = "uk"
        )
        CoverOverrideStore(dao).pin(written.work.id, written.work.mergeKey, pinnedCover)
        val updates = mutableListOf<GlobalSearchUpdate>()
        val settled = repository.searchAllSources("кобзар") { updates += it }

        assertTrue(updates.first().isSearchingSources)
        assertTrue("a matching live claim must have been merged", updates.size >= 3)
        updates.forEach { update ->
            assertEquals(pinnedCover, update.results.single().coverImageUrl)
        }
        assertEquals(pinnedCover, settled.single().coverImageUrl)
    }

    @Test
    fun `diagnostics distinguish local preview from live gather without query text`() = runBlocking {
        ShadowLog.clear()
        catalog(LiveAdapter("t1", listOf(
            book("Кобзар", "Тарас Шевченко", "https://t1.example/kobzar")
        ))).searchAllSources("кобз")

        val messages = ShadowLog.getLogsForTag("SourceCatalog").map { it.msg }
        assertTrue(messages.any { it.contains("path=local_pending local=0 visible=0") })
        assertTrue(messages.any { it.contains("path=live local=0 live=1 sources=1 failed=0") })
        assertTrue(messages.any { it.contains("path=settled local=0 live=1 merged=1 visible=1 failed=0") })
        assertTrue(messages.none { it.contains("кобз", ignoreCase = true) || it.contains("https://") })
    }

    @Test
    fun `catalog search acceptance corpus ranks known works and one edit queries`() = runBlocking {
        val repository = catalog()
        repository.writeWorkEdition(
            sourceId = "t1", title = "Кобзар", author = "Тарас Шевченко", narrator = "Іван Начитувач",
            sourceUrl = "https://t1.example/kobzar", language = "uk", seriesTitle = "Українська класика"
        )
        write("t1", "Лісова пісня", "Леся Українка", "https://t1.example/lisova")
        write("t1", "Тіні забутих предків", "Михайло Коцюбинський", "https://t1.example/tini")
        write("t1", "Захар Беркут", "Іван Франко", "https://t1.example/zakhar")
        write("t1", "Кобзареві думи", "Автор А", "https://t1.example/dumy")
        write("t1", "Кобзар", "Інший Автор", "https://t1.example/other-kobzar")
        val expectedKeys = mapOf(
            "Кобзар" to "кобзар|тарас шевченко",
            "Лісова пісня" to "лісова пісня|леся українка",
            "Тіні забутих предків" to "тіні забутих предків|михайло коцюбинський"
        )
        // Scale distractors use the ordinary mirror/index write door; no search stub.
        db.withTransaction {
            for (i in 0 until 10_000) {
                val title = "Каталогова історія $i"
                val author = if (i < 60) "Кобсар Автор $i" else "Автор каталогу $i"
                val key = MergeKey.keyFor(title, author)
                dao.upsertWorkWithSource(
                    com.slukhayka.audiobooks.data.db.WorkEntity(
                        id = key, mergeKey = key, title = title, author = author, addedAt = i.toLong()
                    ),
                    com.slukhayka.audiobooks.data.db.WorkSourceEntity(
                        id = "$key|t1", workId = key, sourceId = "t1",
                        sourceUrl = "https://t1.example/filler/$i", addedAt = i.toLong()
                    )
                )
            }
        }
        val cases = listOf(
            Triple("Кобзар", "Кобзар", 1),
            Triple("Лісова пісня", "Лісова пісня", 1),
            Triple("Тіні забутих предків", "Тіні забутих предків", 1),
            Triple("лісова піс", "Лісова пісня", 5),
            Triple("забутих пред", "Тіні забутих предків", 5),
            Triple("кобсар", "Кобзар", 5),
            Triple("кобзаар", "Кобзар", 5),
            Triple("кобар", "Кобзар", 5),
            Triple("кобзра", "Кобзар", 5),
            Triple("тобзар", "Кобзар", 5),
            Triple("лісова піснч", "Лісова пісня", 5),
            Triple("Шевченко", "Кобзар", 5),
            Triple("Шевчнко", "Кобзар", 5),
            Triple("Українська класика", "Кобзар", 5),
            Triple("Начитувач", "Кобзар", 5)
        )
        val missed = mutableListOf<String>()
        for ((query, expected, maxRank) in cases) {
            val start = System.nanoTime()
            val results = repository.searchAllSources(query)
            val rank = results.indexOfFirst { it.mergeKey == expectedKeys.getValue(expected) } + 1
            val elapsedMs = (System.nanoTime() - start) / 1_000_000
            println("search1826 query=$query rank=$rank ms=$elapsedMs")
            // The real SourceCatalog facade measured max/p95 310 ms on this
            // fixed 10,006-Work corpus. One second leaves >3x headroom for JVM
            // variation while catching an unbounded correction/hydration path.
            // This is a local Room regression budget, not a live/device SLO.
            assertTrue("source search query=$query took ${elapsedMs}ms (budget 1000ms)", elapsedMs <= 1000)
            if (rank !in 1..maxRank) missed += "$query -> $expected rank=$rank"
        }
        assertTrue("missed acceptance queries: $missed", missed.isEmpty())
        assertTrue(repository.searchAllSources("zzzzzz nonexistent").isEmpty())
    }

    @Test
    fun `unfinished words with one typo find the indexed title and narrator`() = runBlocking {
        write("t1", "Кобзареві думи", "Тарас Шевченко", "https://t1.example/prefix",
            narrator = "Іван Начитувачевський")
        write("t1", "Лісова пісня", "Леся Українка", "https://t1.example/other")
        val repository = catalog()
        for (query in listOf("кобсаре", "кобзааре", "кобаре", "кобзрае", "начитувча")) {
            val results = repository.searchAllSources(query)
            assertEquals("query=$query", listOf("Кобзареві думи"), results.map { it.title })
        }
        assertTrue(repository.searchAllSources("тобсаре").isEmpty())
    }

    @Test
    fun `second confirmed narrator is searchable without changing source ownership`() = runBlocking {
        write("t1", "Кобзар", "Тарас Шевченко", "https://t1.example/first", narrator = "Іван Перший")
        write("t2", "Кобзар", "Тарас Шевченко", "https://t2.example/second", narrator = "Дмитро Другий")
        val repository = catalog()
        val before = repository.searchAllSources("Іван Перший").single()
        val results = repository.searchAllSources("Дмитро Другий")
        assertEquals(listOf("Кобзар"), results.map { it.title })
        assertEquals(setOf("Іван Перший", "Дмитро Другий"), results.single().narrators.toSet())
        assertEquals(before.sources, results.single().sources)
        assertEquals(before.narrator, results.single().narrator)
    }

    @Test
    fun `fast source results appear while a neighboring source is still pending`() = runBlocking {
        val releaseSlow = CompletableDeferred<Unit>()
        val fastPreview = CompletableDeferred<GlobalSearchUpdate>()
        val slow = object : SourceAdapter by LiveAdapter("t2", emptyList()) {
            override suspend fun search(query: String): List<SourceBook> {
                releaseSlow.await()
                return emptyList()
            }
        }
        val fast = LiveAdapter("t1", listOf(book("Кобзар", "Тарас Шевченко", "https://t1.example/fast")))
        val job = async {
            catalog(fast, slow).searchAllSources("кобзар") { update ->
                if (update.results.any { it.title == "Кобзар" } && update.isSearchingSources) fastPreview.complete(update)
            }
        }
        try {
            val preview = withTimeout(10_000) { fastPreview.await() }
            assertEquals(listOf("Кобзар"), preview.results.map { it.title })
            assertTrue(!job.isCompleted)
        } finally {
            releaseSlow.complete(Unit)
            job.await()
        }
    }

    @Test
    fun `expired session matches cannot fill the window ahead of an eligible work`() = runBlocking {
        repeat(50) { i -> write("sluhay", "Кобзар $i", "Автор $i", "https://sluhay.com/stale/$i") }
        write("t1", "Кобзар доступний", "Тарас Шевченко", "https://t1.example/eligible")
        for (query in listOf("ко", "кобз")) {
            assertEquals(listOf("Кобзар доступний"), catalog().searchAllSources(query).map { it.title })
        }
    }

    @Test
    fun `blank author cards keep narrator claims attached to their actual works`() = runBlocking {
        val repository = catalog()
        val first = repository.writeWorkEdition(
            "t1", "Перша історія", "Автор А", "Читач Перший", "https://t1.example/one", language = "uk"
        ).work
        val second = repository.writeWorkEdition(
            "t1", "Друга історія", "Автор Б", "Читач Другий", "https://t1.example/two", language = "uk"
        ).work
        repository.writeWorkEdition("t1", "Перша історія", "Автор А", "Читач Додатковий Перший",
            "https://t1.example/one", language = "uk")
        repository.writeWorkEdition("t1", "Друга історія", "Автор Б", "Читач Додатковий Другий",
            "https://t1.example/two", language = "uk")
        // Existing retained Work identities with incomplete display metadata.
        dao.updateWorkAuthor(first.id, "")
        dao.updateWorkAuthor(second.id, "")
        dao.refreshWorkSearchIndex(first.id)
        dao.refreshWorkSearchIndex(second.id)
        val results = repository.searchAllSources("читач")
        assertEquals(2, results.size)
        val firstCard = results.single { it.title == "Перша історія" }
        val secondCard = results.single { it.title == "Друга історія" }
        assertEquals("https://t1.example/one", firstCard.key)
        assertEquals("https://t1.example/two", secondCard.key)
        assertEquals(setOf("Читач Перший", "Читач Додатковий Перший"), firstCard.narrators.toSet())
        assertEquals(setOf("Читач Другий", "Читач Додатковий Другий"), secondCard.narrators.toSet())
        val wanted = repository.searchAllSources("додатковий перший").single { it.key == "https://t1.example/one" }
        assertEquals(setOf("Читач Перший", "Читач Додатковий Перший"), wanted.narrators.toSet())
    }

    @Test
    fun `an owned rendition narrator is found through the Library Entry link`() = runBlocking {
        val repository = catalog()
        val work = repository.writeWorkEdition(
            "t1", "Кобзар", "Тарас Шевченко", "", "https://t1.example/kobzar", language = "uk"
        ).work
        val narrator = "Особливий " + "Довгий Виконавець ".repeat(6) + "Останній"
        dao.insertAudiobooks(listOf(com.slukhayka.audiobooks.data.db.AudiobookEntity(
            id = "owned-narration", title = "Кобзар", author = "Тарас Шевченко", narrator = narrator,
            description = "", coverDrawableRes = 0, genre = "", sourceUrl = "https://t1.example/owned"
        )))
        dao.upsertLibraryEntry("owned-narration", work.id, false, 0L, 0f)
        dao.insertEdition(com.slukhayka.audiobooks.data.db.EditionEntity(
            "owned-edition", "owned-narration", language = "uk", narrator = narrator
        ))
        // The existing first-only index need not be rebuilt to discover the owned voice.
        val results = repository.searchAllSources("особливий останній")
        assertEquals(listOf("Кобзар"), results.map { it.title })
        assertTrue(narrator in results.single().narrators)
    }

    @Test
    fun `repeated correction retains local claims without exporting aggregate fields`() = runBlocking {
        var exported: Map<String, Any>? = null
        val cache = object : SearchCache {
            override suspend fun readDocument(documentId: String): Map<String, Any>? = null
            override suspend fun writeDocument(documentId: String, document: Map<String, Any>) { exported = document }
        }
        val repository = catalog(searchCache = cache)
        repository.writeWorkEdition("t1", "Кобзар", "Тарас Шевченко", "Іван Перший",
            "https://t1.example/one", language = "uk", seriesTitle = "Поезія")
        repository.writeWorkEdition("t2", "Кобзар", "Тарас Шевченко", "Дмитро Другий",
            "https://t2.example/two", language = "uk")
        val first = repository.searchAllSources("другй").single()
        val repeated = repository.searchAllSources("другй").single()
        assertEquals(first, repeated)
        assertEquals("другий", repeated.correctedQuery)
        assertEquals(setOf("Іван Перший", "Дмитро Другий"), repeated.narrators.toSet())
        assertEquals("Поезія", repeated.seriesTitle)
        val encoded = ((exported!!.getValue("results") as List<*>).single() as Map<*, *>)
        assertTrue("correction is query-local", "correctedQuery" !in encoded)
        assertTrue("owner voices are not public cache metadata", "narrators" !in encoded)
        assertTrue("series lacks public field provenance", "seriesTitle" !in encoded)
        assertNull(repository.searchAllSources("Кобзар").single().correctedQuery)
    }

    @Test
    fun `eligible exact title behind clipped expired exact matches outranks prefixes`() = runBlocking {
        repeat(50) { i -> write("t1", "Кобзареві історії $i", "Автор $i", "https://t1.example/prefix/$i") }
        repeat(50) { i -> write("sluhay", "Кобзар", "Стале джерело $i", "https://sluhay.com/exact/$i") }
        write("t1", "Кобзар", "Тарас Шевченко", "https://t1.example/exact")
        assertEquals("кобзар|тарас шевченко", catalog().searchAllSources("Кобзар").firstOrNull()?.mergeKey)
    }

    @Test
    fun `correction pages agree on distinct voices and keep library entry collisions out of the projection`() = runBlocking {
        val sql = db.openHelper.writableDatabase
        fun edition(id: String, work: String, name: String) {
            sql.execSQL(
                "INSERT INTO editions(id, workId, language, narrator, totalChapters, totalDurationSeconds) VALUES(?, ?, 'uk', ?, 1, 1)",
                arrayOf(id, work, name)
            )
        }
        fun facet(id: String, work: String, name: String?) {
            sql.execSQL("INSERT INTO edition_facets(editionId, workId, narratorId, updatedAt) VALUES(?, ?, ?, 0)",
                arrayOf(id, work, name))
        }
        // Leave a rowid gap so the second query starts beyond the initial range.
        repeat(5) { dao.insertWorkSearchRow("gap", "", "", "", "") }
        for (id in listOf("anchor", "same", "split", "editions", "facets", "collision")) {
            dao.insertWorkSearchRow(id, id, "", "", "")
        }
        dao.deleteWorkSearchRows("gap")
        edition("a", "same", "Іван")
        edition("b", "same", "")
        facet("a", "same", "Іван")
        facet("b", "same", null)
        facet("c", "same", "")
        edition("d", "split", "Іван")
        facet("d", "split", "Олег")
        edition("e", "editions", "Іван")
        edition("f", "editions", "Олег")
        facet("g", "facets", "Іван")
        facet("h", "facets", "Олег")
        dao.upsertLibraryEntry("collision", "split", false, 0L, 0f)
        edition("i", "collision", "Марія")
        edition("j", "collision", "Анна")

        suspend fun page(after: Long, size: Int) =
            dao.workSearchCorrectionCandidates("%anchor%", "%missing%", "%absent%", size, after)
        val all = page(0, 10)
        assertEquals(listOf("anchor", "split", "editions", "facets", "collision"), all.map { it.workId })
        assertEquals(setOf("Іван", "Олег", "Марія", "Анна"), all[1].narrator.trim().split(" ").toSet())
        assertTrue(all.last().narrator.isBlank())
        val first = page(0, 1)
        val rest = page(first.single().rowId, 4)
        assertEquals(all, first + rest)
        assertTrue(page(rest.last().rowId, 4).isEmpty())
    }

    @Test
    fun `legacy first narrator projection discovers the other confirmed rendition`() = runBlocking {
        val repository = catalog()
        val work = repository.writeWorkEdition("t1", "Кобзар", "Тарас Шевченко", "Іван Перший",
            "https://t1.example/one", language = "uk").work
        repository.writeWorkEdition("t2", "Кобзар", "Тарас Шевченко", "Дмитро Другий",
            "https://t2.example/two", language = "uk")
        // The persisted projection shipped before #1826 carried only one voice.
        dao.deleteWorkSearchRows(work.id)
        dao.insertWorkSearchRow(work.id, "кобзар", "тарас шевченко", "", "іван перший")
        val result = repository.searchAllSources("Дмитро Другий").single()
        assertEquals(setOf("Іван Перший", "Дмитро Другий"), result.narrators.toSet())
    }

    @Test
    fun `ambiguous source URL does not acquire an owner narrator aggregate`() = runBlocking {
        val repository = catalog()
        val first = repository.writeWorkEdition("t1", "Перша історія", "Автор А", "Марко Перший",
            "https://t1.example/shared", language = "uk").work
        repository.writeWorkEdition("t1", "Перша історія", "Автор А", "Олег Другий",
            "https://t1.example/shared", language = "uk")
        val other = repository.writeWorkEdition("t1", "Інша історія", "Автор Б", "Наталя Інша",
            "https://t1.example/shared", language = "uk").work
        dao.updateWorkAuthor(first.id, "")
        dao.updateWorkAuthor(other.id, "")
        dao.refreshWorkSearchIndex(first.id)
        dao.refreshWorkSearchIndex(other.id)
        val result = repository.searchAllSources("Олег Другий").single()
        assertEquals("Перша історія", result.title)
        assertEquals(listOf("Марко Перший"), result.narrators)
    }

    @Test
    fun `language selection fills the window with visible works after fifty hidden matches`() = runBlocking {
        repeat(50) { i ->
            write("t1", "Quartz", "Author $i", "https://t1.example/en/$i", language = "en")
        }
        write("t1", "Quartz абетка", "Автор", "https://t1.example/uk", language = "uk")
        val repository = catalog(selection = setOf("uk"))
        assertEquals(51, dao.matchWorkSearch(SearchIndexNormalize.matchQuery("Quartz")!!, 100).size)
        assertEquals(listOf("Quartz абетка"), repository.searchAllSources("Quartz").map { it.title })
        assertEquals(listOf("Quartz абетка"), repository.searchAllSources("Quartz абетка").map { it.title })
    }

    @Test
    fun `keyboard and transliteration page beyond hidden matches`() = runBlocking {
        repeat(50) { i ->
            write("t1", "Темна", "Author $i", "https://t1.example/en/$i", language = "en")
        }
        write("t1", "Темна ріка", "Автор", "https://t1.example/uk", language = "uk")
        val repository = catalog(selection = setOf("uk"))
        for (query in listOf("ntvyf", "temna")) {
            assertEquals(query, listOf("Темна ріка"), repository.searchAllSources(query).map { it.title })
        }
    }

    @Test
    fun `index evidence is reserved for hidden genre description and series number`() = runBlocking {
        val repository = catalog()
        val work = repository.writeWorkEdition("t1", "Ріка", "Автор", "Особливий Голос", "https://t1.example/river",
            seriesTitle = "Обрії", seriesIndex = 7, language = "uk", genreTexts = listOf("Фантастика")).work
        dao.insertAudiobooks(listOf(com.slukhayka.audiobooks.data.db.AudiobookEntity(
            id = "owned-hidden-fields", title = "Ріка", author = "Автор", narrator = "Особливий Голос",
            description = "Обсерваторія", coverDrawableRes = 0, genre = "", sourceUrl = "https://t1.example/owned-river"
        )))
        dao.upsertLibraryEntry("owned-hidden-fields", work.id, false, 0L, 0f)
        dao.refreshWorkSearchIndex(work.id)
        for (query in listOf("Ріка", "Автор", "Особливий Голос", "Обрії")) {
            val card = repository.searchAllSources(query).single()
            assertEquals("Ріка", card.title)
            assertTrue("query=$query is explainable from the card", !card.indexedMatch)
        }
        for (query in listOf("Фантастика", "Обсерваторія", "Обрії 7")) {
            val card = repository.searchAllSources(query).single()
            assertEquals("Ріка", card.title)
            assertTrue("query=$query needs hidden index evidence", card.indexedMatch)
            assertNull(card.correctedQuery)
        }
    }

    @Test
    fun `series number retains direct index evidence after hydration`() = runBlocking {
        val repository = catalog()
        repository.writeWorkEdition("t1", "Ріка", "Автор", "", "https://t1.example/river",
            seriesTitle = "Обрії", seriesIndex = 7, language = "uk")
        val result = repository.searchAllSources("Обрії 7").single()
        assertTrue(result.indexedMatch)
        assertNull(result.correctedQuery)
    }

    @Test
    fun `tombstones cannot fill the window ahead of a visible indexed work`() = runBlocking {
        repeat(50) { i ->
            val title = "Quartz"
            val author = "Author $i"
            write("t1", title, author, "https://t1.example/deleted/$i")
            dao.insertTombstone(TombstoneEntity(bookId = MergeKey.keyFor(title, author)))
        }
        write("t1", "Quartz абетка", "Автор", "https://t1.example/visible")
        assertEquals(listOf("Quartz абетка"), catalog().searchAllSources("Quartz").map { it.title })
    }

    @Test
    fun `window eligibility keeps unknown and mixed language works visible`() = runBlocking {
        repeat(50) { i ->
            write("t1", "Quartz", "Author $i", "https://t1.example/en/$i", language = "en")
        }
        write("t1", "Quartz невідомий", "Автор А", "https://t1.example/unknown", language = "")
        write("t1", "Quartz двомовний", "Автор Б", "https://t1.example/mixed-uk", language = "uk")
        write("t2", "Quartz двомовний", "Автор Б", "https://t2.example/mixed-en", language = "en")
        assertEquals(setOf("Quartz невідомий", "Quartz двомовний"),
            catalog(selection = setOf("uk")).searchAllSources("Quartz").map { it.title }.toSet())
    }

    @Test
    fun `local preview publishes before the source debounce opens`() = runBlocking {
        write("t1", "Кобзар", "Тарас Шевченко", "https://t1.example/local")
        val releaseSources = CompletableDeferred<Unit>()
        val localPreview = CompletableDeferred<GlobalSearchUpdate>()
        var sourceRequests = 0
        val adapter = object : SourceAdapter by LiveAdapter("t1", emptyList()) {
            override suspend fun search(query: String): List<SourceBook> {
                sourceRequests++
                return emptyList()
            }
        }
        val request = async {
            catalog(adapter).searchAllSources("Кобзар", beforeSources = { releaseSources.await() }) { update ->
                localPreview.complete(update)
            }
        }
        try {
            val preview = withTimeout(10_000) { localPreview.await() }
            assertEquals(listOf("Кобзар"), preview.results.map { it.title })
            assertTrue(preview.isSearchingSources)
            assertEquals(0, sourceRequests)
            assertTrue(!request.isCompleted)
        } finally {
            releaseSources.complete(Unit)
            request.await()
        }
        assertEquals(1, sourceRequests)
    }

    @Test
    fun `cancelling during source debounce never sends the obsolete query`() = runBlocking {
        val waitingForSources = CompletableDeferred<Unit>()
        val releaseSources = CompletableDeferred<Unit>()
        var sourceRequests = 0
        val adapter = object : SourceAdapter by LiveAdapter("t1", emptyList()) {
            override suspend fun search(query: String): List<SourceBook> {
                sourceRequests++
                return emptyList()
            }
        }
        val request = async {
            catalog(adapter).searchAllSources("Кобзар", beforeSources = {
                waitingForSources.complete(Unit)
                releaseSources.await()
            })
        }
        withTimeout(10_000) { waitingForSources.await() }
        request.cancel()
        request.join()
        releaseSources.complete(Unit)
        assertEquals(0, sourceRequests)
    }

    @Test
    fun `concurrent public source requests share transport but later retry fetches again`() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val calls = java.util.concurrent.atomic.AtomicInteger()
        val adapter = object : SourceAdapter by LiveAdapter("t1", emptyList()) {
            override val accessMode = com.slukhayka.audiobooks.data.source.SourceAccessMode.DIRECT
            override suspend fun search(query: String): List<SourceBook> {
                calls.incrementAndGet()
                started.complete(Unit)
                release.await()
                return listOf(book("Кобзар", "Тарас Шевченко", "https://t1.example/shared"))
            }
        }
        val repository = catalog(adapter)
        val first = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
            repository.searchSource(adapter, "Кобзар")
        }
        withTimeout(10_000) { started.await() }
        val second = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
            repository.searchSource(adapter, "Кобзар")
        }
        first.cancel()
        first.join()
        release.complete(Unit)
        assertEquals(listOf("Кобзар"), second.await().map { it.title })
        assertEquals(1, calls.get())
        assertEquals(listOf("Кобзар"), repository.searchSource(adapter, "Кобзар").map { it.title })
        assertEquals(2, calls.get())
    }

    @Test
    fun `catalog only Latin phrase recovers a silent soft sign through another full word anchor`() = runBlocking {
        val repository = catalog(selection = setOf("uk"))
        val expected = listOf(
            "pekelnyi fonohraf" to "Пекельний фонограф",
            "z avstraliiskykh pryhod" to "З австралійських пригод",
            // Independent fixture, absent from the replay corpus.
            "silskyi teleskop" to "Сільський телескоп",
        )
        // Force anchor pagination past wrong-word candidates before the right cards.
        repeat(60) { index ->
            for (anchor in listOf("фонограф", "пригод", "телескоп")) {
                repository.writeWorkEdition("t1", "Зелений $anchor $index", "Інший автор $index", "",
                    "https://t1.example/anchor/$anchor/$index", language = "uk")
            }
        }
        expected.forEachIndexed { index, (_, title) ->
            repository.writeWorkEdition("t1", title, "Контрольний автор", "",
                "https://t1.example/soft/$index", seriesTitle = "Архів", seriesIndex = 7, language = "uk")
        }
        repository.writeWorkEdition("t1", "Зелений телескоп", "Чужий автор", "",
            "https://t1.example/wrong-number", seriesTitle = "Архів", seriesIndex = 8, language = "uk")
        assertTrue("these are mirror Works, not owned library fallback candidates", dao.getAllAudiobooksOnce().isEmpty())
        repeat(2) {
            for ((query, title) in expected) {
                assertEquals(query, listOf(title), repository.searchAllSources(query).map { it.title })
            }
            assertEquals(listOf("Сільський телескоп"),
                repository.searchAllSources("silskyi teleskop 7").map { it.title })
            assertTrue("wrong part number must not pass anchor-only retrieval",
                repository.searchAllSources("silskyi teleskop 8").isEmpty())
            assertTrue("the full phrase remains mandatory",
                repository.searchAllSources("silskyi fonohraf").isEmpty())
        }
    }

    @Test
    fun `token fallback does not reload documents already read by full phrase`() = runBlocking {
        write("t1", "Garden of Stars", "Author", "https://t1.example/hydration/exact")
        write("t1", "Garden of Clouds", "Author", "https://t1.example/hydration/other")
        val loadedIds = mutableListOf<String>()
        val trackedDao = object : AudiobookDao by dao {
            override suspend fun workSearchDocuments(ids: List<String>) =
                dao.workSearchDocuments(ids).also { loadedIds.addAll(ids) }
        }
        val repository = SourceCatalog(trackedDao, emptyList(), LibraryImport(trackedDao, context, emptyList()))
        repeat(2) {
            loadedIds.clear()
            val result = repository.searchAllSources("garden of stars")
            assertEquals(listOf("Garden of Stars"), result.map { it.title })
            val targetIds = dao.matchWorkSearch(SearchIndexNormalize.matchQuery("garden of stars")!!, 50)
            assertEquals(1, targetIds.size)
            assertEquals("the direct FTS document is hydrated once despite two token fallback hits",
                1, loadedIds.count { it == targetIds.single() })
        }
    }


    private class LanguageSearchCache : SearchCache {
        val documents = mutableMapOf<String, Map<String, Any>>()
        var writes = 0
        override suspend fun readDocument(documentId: String): Map<String, Any>? = documents[documentId]
        override suspend fun writeDocument(documentId: String, document: Map<String, Any>) {
            documents[documentId] = document
            writes++
        }
    }

    private fun seedMixedSearchLanguages(title: String, url: String, otherLanguage: String) = runBlocking {
        val written = write("t1", title, "Автор обсерваторії", url, language = "en")
        dao.insertEdition(com.slukhayka.audiobooks.data.db.EditionEntity(
            id = "${written.work.id}-second-rendition", workId = written.work.id,
            language = otherLanguage
        ))
        written.work
    }

    @Test
    fun `local search distinguishes two excluded languages from a real unknown rendition through repeated queries`() = runBlocking {
        val unknown = seedMixedSearchLanguages("Обсерваторія тиші", "https://t1.example/unknown-edition", "")
        val excluded = seedMixedSearchLanguages("Обсерваторія вітру", "https://t1.example/known-editions", "pl")
        val cache = LanguageSearchCache()
        for ((selection, expected) in listOf(
            setOf("uk") to setOf(unknown.mergeKey),
            setOf("en") to setOf(unknown.mergeKey, excluded.mergeKey),
            setOf("pl") to setOf(unknown.mergeKey, excluded.mergeKey),
            emptySet<String>() to setOf(unknown.mergeKey, excluded.mergeKey)
        )) {
            val repository = catalog(selection = selection, searchCache = cache)
            repeat(2) {
                val updates = mutableListOf<GlobalSearchUpdate>()
                val cards = repository.searchAllSources("обсерваторія", onUpdate = { updates += it })
                assertEquals(expected, updates.first().results.map { it.mergeKey }.toSet())
                assertEquals(expected, cards.map { it.mergeKey }.toSet())
                assertEquals(cards.size, cards.map { it.key }.distinct().size)
                val cached = cache.getResults("обсерваторія")!!
                assertEquals(cards.flatMap { it.sources }.map { it.url }.toSet(),
                    cached.flatMap { it.sources }.map { it.url }.toSet())
                assertTrue("unbound Edition languages cannot become Source claims in the cache",
                    cached.flatMap { it.sources }.all { it.language.isBlank() })
            }
        }
        assertEquals("the existing cache write path remains available", 8, cache.writes)
    }

    @Test
    fun `a current Ukrainian source claim survives an excluded mirror and repeated cache serialization`() = runBlocking {
        val title = "Меридіан обсерваторії"
        val url = "https://t1.example/current-uk-proof"
        val work = seedMixedSearchLanguages(title, url, "pl")
        val cache = LanguageSearchCache()
        var calls = 0
        val adapter = object : SourceAdapter by LiveAdapter("t1", emptyList()) {
            override suspend fun search(query: String): List<SourceBook> {
                calls++
                return listOf(book(title, "Автор обсерваторії", url))
            }
        }
        val repository = catalog(adapter, selection = setOf("uk"), searchCache = cache)
        repeat(2) { iteration ->
            val updates = mutableListOf<GlobalSearchUpdate>()
            val cards = repository.searchAllSources("меридіан", onUpdate = { updates += it })
            if (iteration == 0) assertTrue("excluded local Editions cannot populate the first preview", updates.first().results.isEmpty())
            assertEquals(listOf(title), cards.map { it.title })
            assertEquals(setOf("uk"), cards.single().sources.map { it.language }.toSet())
            assertEquals(listOf(url), cards.single().sources.map { it.url })
            val cached = cache.getResults("меридіан")!!
            assertEquals(listOf(title), cached.map { it.title })
            assertEquals(setOf("uk"), cached.single().sources.map { it.language }.toSet())
            assertEquals(listOf(title), cached.visibleInContentLanguages(setOf("uk")).map { it.title })
            assertTrue(cached.visibleInContentLanguages(setOf("pl")).isEmpty())
            assertEquals(work.id, dao.getWorkById(work.id)?.id)
        }
        assertEquals("every repeated search still consults the live source", 2, calls)
        assertEquals(2, cache.writes)
    }


    @Test
    fun `current English proof is not overwritten by an unknown local member of the same source`() = runBlocking {
        val title = "Секстант обсерваторії"
        val url = "https://t1.example/current-en-proof"
        seedMixedSearchLanguages(title, url, "")
        val cache = LanguageSearchCache()
        var calls = 0
        val adapter = object : SourceAdapter by LiveAdapter("t1", emptyList()) {
            override suspend fun search(query: String): List<SourceBook> {
                calls++
                return listOf(book(title, "Автор обсерваторії", url).copy(language = "en"))
            }
        }
        val repository = catalog(adapter, selection = setOf("uk"), searchCache = cache)
        repeat(2) {
            val updates = mutableListOf<GlobalSearchUpdate>()
            val cards = repository.searchAllSources("секстант", onUpdate = { updates += it })
            assertEquals(listOf(title), updates.first().results.map { it.title })
            assertTrue("actual excluded Source claim must beat the unbound local unknown", cards.isEmpty())
            val cached = cache.getResults("секстант")!!
            assertEquals(listOf(title), cached.map { it.title })
            assertEquals(setOf("en"), cached.single().sources.map { it.language }.toSet())
            assertTrue(cached.visibleInContentLanguages(setOf("uk")).isEmpty())
        }
        assertEquals(2, calls)
        assertEquals(2, cache.writes)
    }

    @Test
    fun `missing Edition evidence uses declared source language while a real blank rendition stays unknown`() = runBlocking {
        val declared = write("soundbooks", "Призма джерела", "Автор А", "https://sound-books.net/no-edition", language = "").work
        val multilingual = write("librivox", "Призма каталогу", "Автор Б", "https://librivox.org/no-edition", language = "").work
        val unknown = write("soundbooks", "Призма тиші", "Автор В", "https://sound-books.net/blank-edition", language = "").work
        dao.insertEdition(com.slukhayka.audiobooks.data.db.EditionEntity(
            "explicitly-unknown-rendition", unknown.id, language = ""
        ))
        assertTrue(dao.catalogEditionMetadataForKeys(listOf(declared.id)).isEmpty())
        val expectedEnglish = setOf(multilingual.mergeKey, unknown.mergeKey)
        for ((selection, expected) in listOf(
            setOf("en") to expectedEnglish,
            setOf("uk") to setOf(declared.mergeKey, multilingual.mergeKey, unknown.mergeKey),
            emptySet<String>() to setOf(declared.mergeKey, multilingual.mergeKey, unknown.mergeKey)
        )) {
            val updates = mutableListOf<GlobalSearchUpdate>()
            val cards = catalog(selection = selection).searchAllSources("призма", onUpdate = { updates += it })
            assertEquals(expected, updates.first().results.map { it.mergeKey }.toSet())
            assertEquals(expected, cards.map { it.mergeKey }.toSet())
        }
    }

}
