package com.slukhayka.audiobooks.data.db

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * #2275 — [AudiobookDao.narrationsForWork] читає з реальної Room-базі лише
 * стовпці `audiobooks`, потрібні його споживачам.
 *
 * [NarrationsForWorkTest] ганяє fake-DAO і фіксує скоуп/сортування. Цей клас
 * виконує САМЕ SQL-запит проти in-memory Room, бо тікет просить порівняти
 * результат Room до і після звуження проєкції:
 *  - на одному Work живуть дві начитки (дві audiobooks + library_entries +
 *    editions з різними мовами та playback_progress зі швидкістю/позицією);
 *  - повертаються обидві з усіма 14 персистентними полями, у порядку title;
 *  - жоден із JOIN-стовпців (`series*`, `workId`, `mergeKey`, `isFavorite`,
 *    `createdAt`, `download*`, `preferredSpeed`, `language`) не гідрується в
 *    [AudiobookEntity] — це `@Ignore` поля, які Room не заповнює для entity
 *    результату; мова/швидкість/прогрес лишаються у своїх таблицях;
 *  - жанр й опис обох начиток таки потрапляють у `works_fts` через
 *    [AudiobookDao.refreshWorkSearchIndex]; решта споживачів читає з результату
 *    лише персистентні id/title/author/narrator/sourceUrl/coverImageUrl.
 *
 * Наскрізне збереження імпорту, мови, швидкості та прогресу крізь ремонт
 * ідентичності вже доводить `EditionLanguageIdentityTest` (реальна Room),
 * зокрема `repairSplitsTwoSavedVolumesWithoutChangingEitherEditionOrListeningState`;
 * тут — лише відсутній фокус на стовпцях цього запиту.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = android.app.Application::class)
class NarrationsForWorkRoomTest {

    private lateinit var db: AudiobookDatabase
    private lateinit var dao: AudiobookDao

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            AudiobookDatabase::class.java
        ).allowMainThreadQueries().build()
        dao = db.audiobookDao()
    }

    @After
    fun tearDown() = db.close()

    @Test
    fun `дві начитки твору повертаються з персистентних стовпців без JOIN-проєкцій`() = runBlocking {
        val (first, second) = seedTwoNarrations()

        val narrations = dao.narrationsForWork(WORK_ID)

        // Скоуп і порядок, як у fake-тесті, але перевірені реальним SQL.
        assertEquals(listOf(BOOK_1, BOOK_2), narrations.map { it.id })
        // Data-class equals охоплює лише 14 конструкторних (персистентних) полів.
        assertEquals(listOf(first, second), narrations)

        // Ключове твердження #2275: JOIN-стовпці жодним чином не доступні через
        // цей тип повернення. Вони залишаються дефолтами entity навіть попри
        // те, що у work/library_entry/playback_progress/edition є інші значення.
        narrations.forEach { row ->
            assertNull("workId — @Ignore, Room його не гідрує", row.workId)
            assertEquals("mergeKey — @Ignore", "", row.mergeKey)
            assertNull(row.seriesTitle)
            assertNull(row.seriesUrl)
            assertNull(row.seriesIndex)
            assertNull("preferredSpeed живе у playback_progress", row.preferredSpeed)
            assertEquals("language живе в editions", "", row.language)
            assertFalse("isFavorite живе у library_entries", row.isFavorite)
            assertEquals(0f, row.downloadProgress, 0.0001f)
            assertEquals(DownloadState.IDLE, row.downloadState)
            // Дефолт ініціалізується поточним часом конструювання entity;
            // у library_entry.createdAt лежить старе зафіксоване значення.
            assertTrue(row.createdAt > ENTRY_CREATED_AT)
        }

        // Мова, швидкість і прогрес живуть в editions/playback_progress/
        // library_entries, а не в @Ignore полях результату; звуження SELECT
        // їх не зачіпає. Прогрес читається окремими дверима за bookId
        // (сторінка начитки), не цим запитом.
        val edition1 = dao.getEditionForWork(BOOK_1)!!
        assertEquals(LANGUAGE_1, edition1.language)
        assertEquals(NARRATOR_1, edition1.narrator)
        val edition2 = dao.getEditionForWork(BOOK_2)!!
        assertEquals(LANGUAGE_2, edition2.language)
        assertEquals(NARRATOR_2, edition2.narrator)

        val progress1 = dao.getPlaybackProgressSync(BOOK_1)!!
        assertEquals(SPEED_1, progress1.preferredSpeed!!, 0.0001f)
        assertEquals(POSITION_1, progress1.currentPositionSeconds)
        assertEquals(CHAPTER_1, progress1.currentChapterIndex)
        val progress2 = dao.getPlaybackProgressSync(BOOK_2)!!
        assertEquals(SPEED_2, progress2.preferredSpeed!!, 0.0001f)
        assertEquals(POSITION_2, progress2.currentPositionSeconds)
        assertEquals(CHAPTER_2, progress2.currentChapterIndex)

        val entry1 = dao.libraryEntryById(BOOK_1)!!
        assertTrue(entry1.isFavorite)
        assertEquals(DOWNLOAD_PROGRESS_1, entry1.downloadProgress, 0.0001f)
        assertEquals(DownloadState.DOWNLOADING, entry1.downloadState)
        val entry2 = dao.libraryEntryById(BOOK_2)!!
        assertFalse(entry2.isFavorite)
        assertEquals(DOWNLOAD_PROGRESS_2, entry2.downloadProgress, 0.0001f)

        // Сусідній Work і невідомий Work не підмішуються.
        assertEquals(listOf(OTHER_BOOK), dao.narrationsForWork(OTHER_WORK_ID).map { it.id })
        assertTrue(dao.narrationsForWork("missing-work").isEmpty())
    }

    @Test
    fun `жанр і опис обох начиток потрапляють у пошуковий індекс твору`() = runBlocking {
        seedTwoNarrations()

        // Споживач rewriteWorkSearchIndex читає genre/description саме з
        // narrationsForWork і складає їх у FTS-стовпець series.
        dao.refreshWorkSearchIndex(WORK_ID)

        val document = dao.workSearchDocuments(listOf(WORK_ID)).single()
        val indexedSeries = document.series.lowercase()
        for (marker in listOf(GENRE_MARKER_1, DESC_MARKER_1, GENRE_MARKER_2, DESC_MARKER_2)) {
            assertTrue("маркер $marker має бути в індексі: $indexedSeries", marker in indexedSeries)
        }

        // Індекс не лише містить текст, а й відповідає на MATCH за цим токеном
        // (той самий вигляд запиту, що й у SnapshotBatchTest).
        assertEquals(
            listOf(WORK_ID),
            dao.matchWorkSearch(GENRE_MARKER_1, 10)
        )
    }

    /**
     * Повний граф: один Work з двома начитками + сусідній Work з однією.
     * Порядок title: «Барвінок» (Б, U+0411) перед «Явір» (Я, U+042F),
     * тому очікуваний порядок id — BOOK_1, BOOK_2.
     */
    private suspend fun seedTwoNarrations(): Pair<AudiobookEntity, AudiobookEntity> {
        val book1 = AudiobookEntity(
            id = BOOK_1,
            title = "Барвінок",
            author = AUTHOR,
            narrator = NARRATOR_1,
            description = "Детальний опис першої начитки $DESC_MARKER_1",
            coverDrawableRes = 7,
            coverImageUrl = "https://example.com/b1.jpg",
            genre = "Поезія $GENRE_MARKER_1",
            sourceUrl = "https://example.com/b1",
            isDownloaded = true,
            totalDurationSeconds = DURATION_1,
            totalChapters = CHAPTER_1,
            rating = 4.5f,
            sourceTreeUri = "content://tree/b1"
        )
        val book2 = AudiobookEntity(
            id = BOOK_2,
            title = "Явір",
            author = AUTHOR,
            narrator = NARRATOR_2,
            description = "Детальний опис другої начитки $DESC_MARKER_2",
            coverDrawableRes = 3,
            coverImageUrl = "https://example.com/b2.jpg",
            genre = "Проза $GENRE_MARKER_2",
            sourceUrl = "https://example.com/b2",
            isDownloaded = false,
            totalDurationSeconds = DURATION_2,
            totalChapters = CHAPTER_2,
            rating = 3.5f,
            sourceTreeUri = null
        )
        val other = AudiobookEntity(
            id = OTHER_BOOK,
            title = "Чуже",
            author = "Інший Автор",
            narrator = "Оповідань",
            description = "",
            coverDrawableRes = 0,
            coverImageUrl = null,
            genre = "Проза",
            sourceUrl = "local"
        )

        dao.upsertWork(
            WorkEntity(
                id = WORK_ID,
                mergeKey = WORK_KEY,
                title = "Кобзар",
                author = AUTHOR,
                seriesTitle = "Шевченко зібрання",
                seriesUrl = "https://example.com/series",
                seriesIndex = 7
            )
        )
        dao.upsertWork(
            WorkEntity(id = OTHER_WORK_ID, mergeKey = "other-key", title = "Чуже", author = "Інший Автор")
        )
        dao.insertAudiobooks(listOf(book1, book2, other))

        dao.storeLibraryEntry(
            LibraryEntryEntity(
                id = BOOK_1,
                workId = WORK_ID,
                origin = "EXPLICIT_SAVE",
                isFavorite = true,
                createdAt = ENTRY_CREATED_AT,
                downloadProgress = DOWNLOAD_PROGRESS_1,
                downloadState = DownloadState.DOWNLOADING
            )
        )
        dao.storeLibraryEntry(
            LibraryEntryEntity(
                id = BOOK_2,
                workId = WORK_ID,
                origin = "EXPLICIT_SAVE",
                isFavorite = false,
                createdAt = ENTRY_CREATED_AT + 1,
                downloadProgress = DOWNLOAD_PROGRESS_2,
                downloadState = DownloadState.DOWNLOADING
            )
        )
        dao.storeLibraryEntry(
            LibraryEntryEntity(id = OTHER_BOOK, workId = OTHER_WORK_ID, createdAt = ENTRY_CREATED_AT + 2)
        )

        dao.insertEdition(
            EditionEntity(
                id = EDITION_1,
                workId = BOOK_1,
                language = LANGUAGE_1,
                narrator = NARRATOR_1,
                totalChapters = CHAPTER_1,
                totalDurationSeconds = DURATION_1
            )
        )
        dao.insertEdition(
            EditionEntity(
                id = EDITION_2,
                workId = BOOK_2,
                language = LANGUAGE_2,
                narrator = NARRATOR_2,
                totalChapters = CHAPTER_2,
                totalDurationSeconds = DURATION_2
            )
        )

        dao.savePlaybackProgress(
            PlaybackProgressEntity(
                editionId = EDITION_1,
                bookId = BOOK_1,
                currentChapterIndex = CHAPTER_1,
                currentPositionSeconds = POSITION_1,
                lastListenedAt = 111L,
                lastPausedAtEpochMs = 100L,
                preferredSpeed = SPEED_1
            )
        )
        dao.savePlaybackProgress(
            PlaybackProgressEntity(
                editionId = EDITION_2,
                bookId = BOOK_2,
                currentChapterIndex = CHAPTER_2,
                currentPositionSeconds = POSITION_2,
                lastListenedAt = 222L,
                lastPausedAtEpochMs = 200L,
                preferredSpeed = SPEED_2
            )
        )

        // Не-scam джерело: isIndexableWork інакше прибирає Work з FTS (#1002).
        // Невідомий SourceRegistry id має scam == false.
        dao.replaceWorkSource(
            WorkSourceEntity(
                id = "source-1",
                workId = WORK_ID,
                sourceId = "test-direct-source",
                sourceUrl = "https://example.com/w1"
            )
        )

        return book1 to book2
    }

    private companion object {
        const val WORK_ID = "work-kobzar"
        const val OTHER_WORK_ID = "work-other"
        const val WORK_KEY = "kobzar|shevchenko"
        const val AUTHOR = "Тарас Шевченко"

        const val BOOK_1 = "b1"
        const val BOOK_2 = "b2"
        const val OTHER_BOOK = "other"
        const val EDITION_1 = "ed-b1"
        const val EDITION_2 = "ed-b2"

        const val NARRATOR_1 = "Іван Франко"
        const val NARRATOR_2 = "Петро Степан"
        const val LANGUAGE_1 = "uk"
        const val LANGUAGE_2 = "en"

        const val ENTRY_CREATED_AT = 1_700_000_000_000L
        const val DOWNLOAD_PROGRESS_1 = 0.42f
        const val DOWNLOAD_PROGRESS_2 = 0.7f
        const val SPEED_1 = 1.25f
        const val SPEED_2 = 1.75f
        const val POSITION_1 = 321L
        const val POSITION_2 = 654L
        const val CHAPTER_1 = 12
        const val CHAPTER_2 = 34
        const val DURATION_1 = 1234L
        const val DURATION_2 = 4321L

        // ASCII-маркери: FTS4 простий токенайзер і нормалізація MergeKey
        // стабільно залишають літери/цифри, без залежності від кирилиці.
        const val GENRE_MARKER_1 = "barvgenre777"
        const val DESC_MARKER_1 = "barvdesc777"
        const val GENRE_MARKER_2 = "yavirgenre888"
        const val DESC_MARKER_2 = "yavirdesc888"
    }
}
