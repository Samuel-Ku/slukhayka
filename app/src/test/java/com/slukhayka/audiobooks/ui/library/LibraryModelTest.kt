package com.slukhayka.audiobooks.ui.library

import com.slukhayka.audiobooks.R
import com.slukhayka.audiobooks.data.db.AudiobookEntity
import com.slukhayka.audiobooks.data.db.ChapterEntity
import com.slukhayka.audiobooks.data.db.PlaybackProgressEntity
import com.slukhayka.audiobooks.data.db.WorkFacts
import com.slukhayka.audiobooks.data.recommend.LocalRecommendationRanker
import com.slukhayka.audiobooks.data.recommend.RecommendationEngine.Candidate
import com.slukhayka.audiobooks.data.recommend.RecommendationPersonalization
import com.slukhayka.audiobooks.ui.library.RemainingTimeUnits
import com.slukhayka.audiobooks.ui.library.formatRemainingTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pure JVM tests for the wayfinder #39 library model (no Robolectric). */
class LibraryModelTest {

    // --- fixtures ----------------------------------------------------------

    private fun book(
        id: String,
        title: String,
        author: String = "Автор",
        narrator: String = "Читець",
        sourceUrl: String = "https://4read.org/$id.html",
        isDownloaded: Boolean = false,
        isFavorite: Boolean = false,
        seriesTitle: String? = null,
        seriesIndex: Int? = null,
        totalDurationSeconds: Long = 0L,
        createdAt: Long = 0L,
        mergeKey: String = ""
    ) = AudiobookEntity(
        id = id,
        title = title,
        author = author,
        narrator = narrator,
        description = "",
        coverDrawableRes = 0,
        genre = "",
        sourceUrl = sourceUrl,
        isDownloaded = isDownloaded,
        totalDurationSeconds = totalDurationSeconds
    ).also {
        // ADR-0009: @Ignore projections set in place.
        it.isFavorite = isFavorite
        it.seriesTitle = seriesTitle
        it.seriesIndex = seriesIndex
        it.createdAt = createdAt
        // ADR-0010: @Ignore projection; blank = local import with no Work.
        it.mergeKey = mergeKey
    }

    private fun chapter(bookId: String, index: Int, duration: Long) = ChapterEntity(
        id = "$bookId-ch$index",
        bookId = bookId,
        chapterIndex = index,
        title = "Глава ${index + 1}",
        durationSeconds = duration
    )

    private fun progress(
        bookId: String,
        chapterIndex: Int = 0,
        position: Long = 0L,
        lastListenedAt: Long = 0L,
        isCompleted: Boolean = false
    ) = PlaybackProgressEntity(
        // ADR-0007: progress is Edition-keyed — one row per rendition.
        editionId = "ed-$bookId",
        bookId = bookId,
        currentChapterIndex = chapterIndex,
        currentPositionSeconds = position,
        lastListenedAt = lastListenedAt,
        isCompleted = isCompleted
    )

    @Test
    fun `saved work stays eligible until any edition starts even with unknown duration`() {
        val first = LibraryBook(book("first", "Книга", mergeKey = "shared"), null, 0, 0)
        val second = LibraryBook(book("second", "Книга", mergeKey = "shared"), null, 0, 0)
        val ranker = LocalRecommendationRanker()
        fun visible(secondEdition: LibraryBook) = ranker.rank(
            listOf(Candidate("shared", "Книга"), Candidate("other", "Інша книга")),
            emptyList(), excludedWorkIds = listOf(first, secondEdition).excludedRecommendationIds()
        ).map { it.candidate.title }.sorted()

        assertEquals(listOf("Інша книга", "Книга"), visible(second))
        assertEquals(listOf("Інша книга"), visible(second.copy(progress = progress("second", position = 12))))
    }

    @Test
    fun `a verified local edition survives a source refusal until another edition starts`() {
        val saved = LibraryBook(book("first", "Книга", isDownloaded = true, mergeKey = "shared"), null, 0, 0)
        val local = saved.copy(hasReadableLocalCopy = true)
        val started = LibraryBook(book("second", "Книга", mergeKey = "shared"), progress("second", position = 12), 0, 0)
        fun visible(vararg editions: LibraryBook) = LocalRecommendationRanker().rank(
            listOf(Candidate("shared", "Книга"), Candidate("other", "Інша книга")), emptyList(),
            excludedWorkIds = editions.toList().excludedRecommendationIds(setOf("shared"))
        ).map { it.candidate.id }.sorted()

        assertEquals(listOf("other"), visible(saved))
        assertEquals(listOf("other", "shared"), visible(local))
        assertEquals(listOf("other"), visible(started, local))
        assertEquals(listOf("other"), visible(local, started))
    }

    @Test
    fun `neutral rating after library removal excludes only the known work from discoveries`() {
        val rating = RecommendationPersonalization.WorkBehavior("known", "Книга", rating = 3)
        val signals = RecommendationPersonalization.signalsFor(listOf(rating), 0L)
        assertTrue(signals.isEmpty())
        val picks = LocalRecommendationRanker().rank(
            listOf(Candidate("known", "Книга", "Автор"), Candidate("new", "Новела", "Автор")),
            signals, excludedWorkIds = emptyList<LibraryBook>().excludedRecommendationIds(ratedWorks = listOf(rating))
        )
        assertEquals(listOf("new"), picks.map { it.candidate.id })
    }

    @Test
    fun `refresh tier and recommendation weight change together at exact playback boundaries`() {
        fun signal(position: Long, duration: Long = 100L): Pair<Int, Double> {
            val entry = LibraryBook(book("a", "Книга"), progress("a", position = position), position, duration)
            val behavior = entry.recommendationBehavior(emptyMap(), emptyMap())
            val weight = RecommendationPersonalization.signalsFor(listOf(behavior), 0).singleOrNull()?.weight
            return entry.recommendationProgressTier to (weight ?: 0.0)
        }

        assertEquals(0 to 0.0, signal(70, 0))
        assertEquals(0 to 0.0, signal(29))
        assertEquals(1 to 0.25, signal(30))
        assertEquals(1 to 0.25, signal(69))
        assertEquals(2 to 0.5, signal(70))
        assertEquals(2 to 0.5, signal(71))
    }

    @Test
    fun `only a rating for the work can suppress similar suggestions after completion`() {
        val work = book("edition", "Intermezzo", mergeKey = "canonical").also { it.workId = "work" }
        val completed = LibraryBook(work, progress("edition", isCompleted = true), 100, 100)
        val facts = mapOf("canonical" to WorkFacts("canonical", "Новела"))
        val catalog = listOf(Candidate("canonical", "Intermezzo", genre = "Новела"),
            Candidate("song", "Пісня", genre = "Пісня"),
            Candidate("novella", "Камінний хрест", genre = "Новела"))
        val ranker = LocalRecommendationRanker()
        fun recommendations(ratings: Map<String, Int>): List<String> {
            val behavior = completed.recommendationBehavior(facts, ratings)
            return ranker.rank(catalog, RecommendationPersonalization.signalsFor(listOf(behavior), 0),
                popularityByWorkId = mapOf("song" to 1.0)).map { it.candidate.title }
        }

        assertEquals(listOf("Камінний хрест", "Пісня"), recommendations(emptyMap()))
        assertEquals(listOf("Пісня"), recommendations(mapOf("work" to 1, "edition" to 5)))
        assertEquals(listOf("Камінний хрест", "Пісня"), recommendations(mapOf("edition" to 1)))
    }

    // --- buildLibraryBooks -------------------------------------------------

    @Test
    fun `cumulative position adds previous chapters plus in-chapter offset`() {
        val b = book("a", "Книга")
        val chapters = listOf(chapter("a", 0, 600L), chapter("a", 1, 600L), chapter("a", 2, 600L))
        val p = progress("a", chapterIndex = 1, position = 300L)

        val built = buildLibraryBooks(listOf(b), listOf(p), mapOf("a" to chapters)).single()

        assertEquals(900L, built.cumulativePositionSeconds)
        assertEquals(1800L, built.totalDurationSeconds)
        assertEquals(0.5f, built.percent, 0.0001f)
        assertEquals(900L, built.remainingSeconds)
        assertTrue(built.isListening)
        assertFalse(built.isCompleted)
    }

    // Same root cause as the player bug (2026-08-08): unplayed chapters carry
    // durationSeconds = 0, so summing them under-reports the book. The site
    // total is authoritative; unknown chapters are spread so the card shows
    // the real book length.
    @Test
    fun `authoritative book total wins over the shrunken sum of known chapters`() {
        val b = book("a", "Книга", totalDurationSeconds = 60_071L)
        // Only chapter 0 was played (real duration); the rest unknown.
        val chapters = listOf(chapter("a", 0, 1205L), chapter("a", 1, 0L), chapter("a", 2, 0L))
        val p = progress("a", chapterIndex = 1, position = 452L)

        val built = buildLibraryBooks(listOf(b), listOf(p), mapOf("a" to chapters)).single()

        assertEquals(60_071L, built.totalDurationSeconds)
        // Position: known ch0 (1205) + in-chapter offset (452).
        assertEquals(1205L + 452L, built.cumulativePositionSeconds)
        assertTrue(built.percent in 0f..1f)
        assertTrue(built.isListening)
    }

    @Test
    fun `total duration falls back to the book stamp when there are no chapters`() {
        val b = book("a", "Книга", totalDurationSeconds = 3600L)
        val p = progress("a", position = 900L)

        val built = buildLibraryBooks(listOf(b), listOf(p), emptyMap()).single()

        assertEquals(3600L, built.totalDurationSeconds)
        assertEquals(0.25f, built.percent, 0.0001f)
        assertEquals(2700L, built.remainingSeconds)
    }

    // #1187 / ADR-0014 — the honest half of the same rule. When no total proves
    // the book's length, `percent` is 0f as the SENTINEL for "unknown", and the
    // card must not read it as a real «0%». `knownPercent` is the number the
    // card renders, so null here is the proof that it renders nothing (and
    // draws no empty bar) instead.
    @Test
    fun `a book whose files were never measured shows no percent at all`() {
        val b = book("a", "Локальна книга")
        // The only chapter's file could not be measured, so its duration is 0.
        val chapters = listOf(chapter("a", 0, 0L))
        val p = progress("a", chapterIndex = 0, position = 3L)

        val built = buildLibraryBooks(listOf(b), listOf(p), mapOf("a" to chapters)).single()

        assertEquals(0L, built.totalDurationSeconds)
        assertEquals(0f, built.percent, 0.0001f)
        // The book is being listened to — the reachable case the review named:
        // it becomes the «Продовжити» card with no total at all.
        assertTrue(built.isListening)
        assertNull(built.knownPercent)
    }

    @Test
    fun `a book with a proven total keeps showing the percent the card renders`() {
        val b = book("a", "Книга", totalDurationSeconds = 3600L)
        val p = progress("a", position = 900L)

        val built = buildLibraryBooks(listOf(b), listOf(p), emptyMap()).single()

        assertEquals(25, built.knownPercent)
    }

    @Test
    fun `no progress means zero position and not listening`() {
        val b = book("a", "Книга")
        val built = buildLibraryBooks(listOf(b), emptyList(), emptyMap()).single()

        assertEquals(0L, built.cumulativePositionSeconds)
        assertEquals(0f, built.percent, 0.0001f)
        assertFalse(built.isListening)
        assertFalse(built.isCompleted)
        assertEquals(0L, built.lastListenedAt)
    }

    @Test
    fun `completed progress or position at the end marks the book completed`() {
        val b = book("a", "Книга")
        val chapters = listOf(chapter("a", 0, 600L))

        val flagCompleted = buildLibraryBooks(
            listOf(b), listOf(progress("a", isCompleted = true)), mapOf("a" to chapters)
        ).single()
        assertTrue(flagCompleted.isCompleted)
        assertFalse(flagCompleted.isListening)

        val positionAtEnd = buildLibraryBooks(
            listOf(b), listOf(progress("a", position = 600L)), mapOf("a" to chapters)
        ).single()
        assertTrue(positionAtEnd.isCompleted)
    }

    @Test
    fun `local and online books are told apart by the source url`() {
        val local = buildLibraryBooks(listOf(book("l", "Локальна", sourceUrl = "")), emptyList(), emptyMap()).single()
        val online = buildLibraryBooks(listOf(book("o", "Онлайн")), emptyList(), emptyMap()).single()

        assertTrue(local.isLocal)
        assertFalse(online.isLocal)
    }

    // --- spec-15 T6: the multi-source badge and the online chip -------------

    @Test
    fun `source badge shows the real source not a hardcoded 4read`() {
        val sluhay = buildLibraryBooks(
            listOf(book("s", "Пасажир", sourceUrl = "https://sluhay.com/pasazhir.html")), emptyList(), emptyMap()
        ).single()
        val soundbooks = buildLibraryBooks(
            listOf(book("sb", "Темна матерія", sourceUrl = "https://sound-books.net/x.html")), emptyList(), emptyMap()
        ).single()
        val fourRead = buildLibraryBooks(
            listOf(book("4", "Кобзар")), emptyList(), emptyMap()
        ).single()
        val local = buildLibraryBooks(
            listOf(book("l", "Локальна", sourceUrl = "")), emptyList(), emptyMap()
        ).single()
        // #850 — a host no source claims must not print its internal id.
        val unrecognised = buildLibraryBooks(
            listOf(book("u", "Щось із невідомого хоста", sourceUrl = "https://example.invalid/book.html")),
            emptyList(),
            emptyMap()
        ).single()

        assertEquals("", unrecognised.sourceName)
        assertEquals("Sluhay", sluhay.sourceName)
        assertEquals("Sound-Books", soundbooks.sourceName)
        // #741 — a removed/scam source is not branded at all: no chip.
        assertEquals("", fourRead.sourceName)
        assertEquals("Локальна", local.sourceName)
    }

    @Test
    fun `online filter means any source and its chip label says so`() {
        // The filter selects every non-local book regardless of the source.
        val items = buildLibraryBooks(
            listOf(
                book("local", "Локальна", sourceUrl = ""),
                book("sluhay", "Пасажир", sourceUrl = "https://sluhay.com/pasazhir.html"),
                book("soundbooks", "Темна матерія", sourceUrl = "https://sound-books.net/x.html"),
                book("lihtar", "Слово", sourceUrl = "https://lihtar.in.ua/biblioteka/slovo")
            ),
            emptyList(), emptyMap()
        )

        assertEquals(
            setOf("sluhay", "soundbooks", "lihtar"),
            idSet(filterAndSortLibrary(items, LibraryFilter.ONLINE, LibrarySort.TITLE, ""))
        )
        // Spec-15 T6: the chip says «Онлайн», not the dated «4read».
        // spec-46 T08 (#569): the label is a resource — the EN build reads
        // "Online" off the very same enum entry.
        assertEquals(R.string.lib_filter_online, LibraryFilter.ONLINE.labelRes)
    }

    // --- filters -----------------------------------------------------------

    private val filterBooks = listOf(
        book("local", "Альфа", sourceUrl = "", isDownloaded = true, isFavorite = true,
            seriesTitle = "Серія", createdAt = 100L),
        book("online-b", "Бета", author = "Андрій", createdAt = 200L),
        book("online-c", "Гамма", createdAt = 300L)
    )
    private val filterItems = buildLibraryBooks(
        filterBooks,
        listOf(
            progress("local", position = 120L, lastListenedAt = 100L),
            progress("online-c", isCompleted = true)
        ),
        emptyMap(),
        // #1163 — «На пристрої» follows the readable copy on disk, so the set is
        // an input. Only the local import has one here; the source books do not.
        onDeviceBookIds = setOf("local")
    )

    @Test
    fun `every quick filter selects exactly its set`() {
        assertEquals(setOf("local", "online-b", "online-c"), idSet(filterAndSortLibrary(filterItems, LibraryFilter.ALL, LibrarySort.TITLE, "")))
        // Spec-28 #193: «Нові» = never started — only the book with no progress
        // row at all (online-b) qualifies; a started or completed book does not.
        assertEquals(setOf("online-b"), idSet(filterAndSortLibrary(filterItems, LibraryFilter.NEW, LibrarySort.TITLE, "")))
        assertEquals(setOf("local"), idSet(filterAndSortLibrary(filterItems, LibraryFilter.LISTENING, LibrarySort.TITLE, "")))
        assertEquals(setOf("online-c"), idSet(filterAndSortLibrary(filterItems, LibraryFilter.COMPLETED, LibrarySort.TITLE, "")))
        assertEquals(setOf("local"), idSet(filterAndSortLibrary(filterItems, LibraryFilter.DOWNLOADED, LibrarySort.TITLE, "")))
        assertEquals(setOf("local"), idSet(filterAndSortLibrary(filterItems, LibraryFilter.LOCAL, LibrarySort.TITLE, "")))
        assertEquals(setOf("online-b", "online-c"), idSet(filterAndSortLibrary(filterItems, LibraryFilter.ONLINE, LibrarySort.TITLE, "")))
        assertEquals(setOf("local"), idSet(filterAndSortLibrary(filterItems, LibraryFilter.FAVORITE, LibrarySort.TITLE, "")))
    }

    // Spec-28 #193: «Нові» means "never started" — no playback progress row
    // at all, not even one at 0:00. It completes the Нові/Слухаю/Завершені
    // trilogy and is a pure predicate (progress == null), not a schema change.
    @Test
    fun `new status means never started - an opened book is not new even at zero position`() {
        val neverStarted = buildLibraryBooks(listOf(book("n", "Нова")), emptyList(), emptyMap()).single()
        // A progress row at 0:00 still proves the book was opened/started.
        val openedOnce = buildLibraryBooks(
            listOf(book("o", "Відкрита")),
            listOf(progress("o", chapterIndex = 0, position = 0L)),
            emptyMap()
        ).single()

        assertTrue(neverStarted.isNew)
        assertFalse(openedOnce.isNew)
        assertNull(neverStarted.progress)

        assertEquals(
            setOf("n"),
            idSet(filterAndSortLibrary(listOf(openedOnce, neverStarted), LibraryFilter.NEW, LibrarySort.TITLE, ""))
        )
    }

    @Test
    fun `new status is independent of downloaded and favorite flags`() {
        val items = buildLibraryBooks(
            listOf(
                book("downloaded-new", "Завантажена нова", isDownloaded = true),
                book("downloaded-started", "Завантажена відкрита", isDownloaded = true),
                book("favorite-new", "Обрана нова", isFavorite = true)
            ),
            listOf(progress("downloaded-started", position = 10L)),
            emptyMap(),
            // The two downloaded books have their copies on disk (#1163).
            onDeviceBookIds = setOf("downloaded-new", "downloaded-started")
        )

        // «Нові» cares only about progress: both untouched books qualify, the
        // started one does not — downloaded/favorite flags play no part.
        assertEquals(
            setOf("downloaded-new", "favorite-new"),
            idSet(filterAndSortLibrary(items, LibraryFilter.NEW, LibrarySort.TITLE, ""))
        )
        assertEquals(
            setOf("downloaded-new", "downloaded-started"),
            idSet(filterAndSortLibrary(items, LibraryFilter.DOWNLOADED, LibrarySort.TITLE, ""))
        )
        assertEquals(
            setOf("favorite-new"),
            idSet(filterAndSortLibrary(items, LibraryFilter.FAVORITE, LibrarySort.TITLE, ""))
        )
    }

    // #1163 — the fourth status chip is «На пристрої», and the predicate behind
    // it is the readable copy, not the historical isDownloaded flag: a book
    // whose directory was cleared is not on the device however loudly its flag
    // says otherwise, and a copy that IS there counts even with the flag off.
    // The owner decision of 2026-10-11 also made this chip the home of the
    // local imports' readable files, which is why «copy-only» is local here.
    @Test
    fun `on device means a readable copy, not the historical downloaded flag`() {
        val items = buildLibraryBooks(
            listOf(
                book("flag-only", "Лише прапорець", isDownloaded = true),
                book("copy-only", "Лише копія", sourceUrl = "", isDownloaded = false)
            ),
            emptyList(),
            emptyMap(),
            onDeviceBookIds = setOf("copy-only")
        )

        val onDevice = filterAndSortLibrary(items, LibraryFilter.DOWNLOADED, LibrarySort.TITLE, "")
        assertEquals(setOf("copy-only"), idSet(onDevice))
        assertTrue(onDevice.single().isOnDevice)
        assertFalse(items.first { it.book.id == "flag-only" }.isOnDevice)
        // Its own flag is still readable off the card — the filter just does not
        // trust it for «на пристрої».
        assertTrue(items.first { it.book.id == "flag-only" }.book.isDownloaded)
    }

    @Test
    fun `search matches title author and series case-insensitively`() {
        assertEquals(setOf("local"), idSet(filterAndSortLibrary(filterItems, LibraryFilter.ALL, LibrarySort.TITLE, "альфа")))
        assertEquals(setOf("online-b"), idSet(filterAndSortLibrary(filterItems, LibraryFilter.ALL, LibrarySort.TITLE, "андрій")))
        assertEquals(setOf("local"), idSet(filterAndSortLibrary(filterItems, LibraryFilter.ALL, LibrarySort.TITLE, "СЕРІЯ")))
        assertEquals(emptySet<String>(), idSet(filterAndSortLibrary(filterItems, LibraryFilter.ALL, LibrarySort.TITLE, "неіснує")))
    }

    @Test
    fun `search and filter compose`() {
        // Search narrows the downloaded set to the local book only.
        assertEquals(
            setOf("local"),
            idSet(filterAndSortLibrary(filterItems, LibraryFilter.DOWNLOADED, LibrarySort.TITLE, "альфа"))
        )
    }

    // --- sorting -----------------------------------------------------------

    @Test
    fun `title sort is alphabetical`() {
        val items = listOf("c", "a", "b").map { buildLibraryBooks(listOf(book(it, it)), emptyList(), emptyMap()).single() }
        assertEquals(listOf("a", "b", "c"), ids(filterAndSortLibrary(items, LibraryFilter.ALL, LibrarySort.TITLE, "")))
    }

    @Test
    fun `author sort puts blank authors last and sorts the rest`() {
        val items = listOf(
            buildLibraryBooks(listOf(book("noauthor", "Книга", author = "")), emptyList(), emptyMap()).single(),
            buildLibraryBooks(listOf(book("z", "Зета", author = "Зоя")), emptyList(), emptyMap()).single(),
            buildLibraryBooks(listOf(book("a", "Альфа", author = "Андрій")), emptyList(), emptyMap()).single()
        )
        assertEquals(listOf("a", "z", "noauthor"), ids(filterAndSortLibrary(items, LibraryFilter.ALL, LibrarySort.AUTHOR, "")))
    }

    @Test
    fun `recently listened sorts by last listen descending with never-listened last`() {
        val items = listOf(
            buildLibraryBooks(listOf(book("never", "Ніколи")), emptyList(), emptyMap()).single(),
            buildLibraryBooks(listOf(book("old", "Старе")), listOf(progress("old", lastListenedAt = 100L)), emptyMap()).single(),
            buildLibraryBooks(listOf(book("new", "Нове")), listOf(progress("new", lastListenedAt = 300L)), emptyMap()).single()
        )
        assertEquals(listOf("new", "old", "never"), ids(filterAndSortLibrary(items, LibraryFilter.ALL, LibrarySort.RECENTLY_LISTENED, "")))
    }

    @Test
    fun `recently added sorts by creation time descending`() {
        val items = listOf(
            buildLibraryBooks(listOf(book("old", "Старе", createdAt = 100L)), emptyList(), emptyMap()).single(),
            buildLibraryBooks(listOf(book("new", "Нове", createdAt = 300L)), emptyList(), emptyMap()).single()
        )
        assertEquals(listOf("new", "old"), ids(filterAndSortLibrary(items, LibraryFilter.ALL, LibrarySort.RECENTLY_ADDED, "")))
    }

    @Test
    fun `progress sort ascends from not started to finished`() {
        val half = buildLibraryBooks(
            listOf(book("half", "Половина")),
            listOf(progress("half", position = 300L)),
            mapOf("half" to listOf(chapter("half", 0, 600L)))
        ).single()
        val none = buildLibraryBooks(listOf(book("none", "Нуль")), emptyList(), emptyMap()).single()
        val done = buildLibraryBooks(
            listOf(book("done", "Готово")),
            listOf(progress("done", position = 600L)),
            mapOf("done" to listOf(chapter("done", 0, 600L)))
        ).single()

        assertEquals(
            listOf("none", "half", "done"),
            ids(filterAndSortLibrary(listOf(done, none, half), LibraryFilter.ALL, LibrarySort.PROGRESS, ""))
        )
    }

    @Test
    fun `duration sort goes longest first`() {
        val items = listOf(
            buildLibraryBooks(listOf(book("short", "Коротка", totalDurationSeconds = 600L)), emptyList(), emptyMap()).single(),
            buildLibraryBooks(listOf(book("long", "Довга", totalDurationSeconds = 7200L)), emptyList(), emptyMap()).single()
        )
        assertEquals(listOf("long", "short"), ids(filterAndSortLibrary(items, LibraryFilter.ALL, LibrarySort.DURATION, "")))
    }

    @Test
    fun `title breaks ties deterministically`() {
        // Two books at the same progress — the secondary title sort decides.
        val items = listOf(
            buildLibraryBooks(listOf(book("b", "Бета")), emptyList(), emptyMap()).single(),
            buildLibraryBooks(listOf(book("a", "Альфа")), emptyList(), emptyMap()).single()
        )
        assertEquals(listOf("a", "b"), ids(filterAndSortLibrary(items, LibraryFilter.ALL, LibrarySort.PROGRESS, "")))
    }

    // --- formatRemainingTime ------------------------------------------------
    // v1.4: the bucket logic is pure; the units are injected. The literal
    // impl pins the UK shapes; the resource-backed resolver (used by the
    // composables) renders the same text in uk locale — EN renders the
    // remaining_units_* EN twins instead of mixed-language units.
    private val ukUnits = object : RemainingTimeUnits {
        override fun hoursMinutes(hours: Long, minutes: Long) = "$hours год $minutes хв"
        override fun hours(hours: Long) = "$hours год"
        override fun minutes(minutes: Long) = "$minutes хв"
        override fun singleMinute() = "1 хв"
    }

    @Test
    fun `remaining time formats hours and minutes`() {
        assertEquals("—", formatRemainingTime(0L, ukUnits))
        assertEquals("—", formatRemainingTime(-5L, ukUnits))
        assertEquals("1 хв", formatRemainingTime(45L, ukUnits))
        assertEquals("45 хв", formatRemainingTime(45 * 60L, ukUnits))
        assertEquals("4 год 12 хв", formatRemainingTime(4 * 3600L + 12 * 60L, ukUnits))
        assertEquals("4 год", formatRemainingTime(4 * 3600L, ukUnits))
    }

    // --- ADR-0007: multiple progress rows (one per Edition) dedup to one card

    @Test
    fun `per-edition progress rows collapse into one card with the latest`() {
        val b = book("b", "Бета")
        val progress = listOf(
            progress("b", chapterIndex = 0, position = 10L, lastListenedAt = 100L).copy(editionId = "ed-soundbooks"),
            progress("b", chapterIndex = 0, position = 400L, lastListenedAt = 300L).copy(editionId = "ed-audiobookmp3")
        )

        val cards = buildLibraryBooks(listOf(b), progress, emptyMap())

        assertEquals(1, cards.size)
        // The card reflects the latest-listened rendition row.
        assertEquals(400L, cards.single().progress?.currentPositionSeconds)
        assertEquals(300L, cards.single().lastListenedAt)
    }

    // --- ADR-0011: siblingNarrations — the other rendition cards of a Work ---

    @Test
    fun `siblings are the other cards sharing the same work merge key`() {
        val self = book("self", "Книга", narrator = "Читець", mergeKey = "книга|автор")
        val other = book("other", "Книга", narrator = "Інший", mergeKey = "книга|автор")
        val foreign = book("foreign", "Інша книга", narrator = "Читець", mergeKey = "інша|автор")
        val local = book("local", "Книга", narrator = "Читець", mergeKey = "")

        val siblings = siblingNarrations(listOf(self, other, foreign, local), self.id, "книга|автор")

        assertEquals(listOf("other"), siblings.map { it.id })
    }

    @Test
    fun `siblings exclude the card itself and blank-key rows`() {
        val a = book("a", "Книга", narrator = "Читець", mergeKey = "книга|автор")
        val b = book("b", "Книга", narrator = "Другий", mergeKey = "книга|автор")

        val fromA = siblingNarrations(listOf(a, b), a.id, "книга|автор")
        val fromB = siblingNarrations(listOf(a, b), b.id, "книга|автор")

        assertEquals(listOf("b"), fromA.map { it.id })
        assertEquals(listOf("a"), fromB.map { it.id })
    }

    @Test
    fun `siblings are sorted by narrator case-insensitively`() {
        val self = book("self", "Книга", narrator = "Читець", mergeKey = "книга|автор")
        val z = book("z", "Книга", narrator = "Зоя", mergeKey = "книга|автор")
        val a = book("a", "Книга", narrator = "Анна", mergeKey = "книга|автор")
        val b = book("b", "Книга", narrator = "богдан", mergeKey = "книга|автор")

        val siblings = siblingNarrations(listOf(self, z, a, b), self.id, "книга|автор")

        assertEquals(listOf("a", "b", "z"), siblings.map { it.id })
    }

    @Test
    fun `a work with one rendition has no siblings`() {
        val solo = book("solo", "Книга", mergeKey = "книга|автор")
        val foreign = book("foreign", "Інша", mergeKey = "інша|автор")

        assertTrue(siblingNarrations(listOf(solo, foreign), solo.id, "книга|автор").isEmpty())
    }

    // --- helpers ------------------------------------------------------------

    private fun ids(items: List<LibraryBook>): List<String> = items.map { it.book.id }

    private fun idSet(items: List<LibraryBook>): Set<String> = ids(items).toSet()
}
