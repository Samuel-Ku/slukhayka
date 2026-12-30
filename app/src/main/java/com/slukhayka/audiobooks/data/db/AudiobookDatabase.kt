package com.slukhayka.audiobooks.data.db

import android.content.Context
import androidx.annotation.VisibleForTesting
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.slukhayka.audiobooks.data.duration.DurationBuckets
import com.slukhayka.audiobooks.data.facets.FacetIdentity
import com.slukhayka.audiobooks.data.facets.GenreIdentity
import com.slukhayka.audiobooks.data.facets.NormalizedGenre
import com.slukhayka.audiobooks.data.metadata.DurationSanity
import com.slukhayka.audiobooks.data.metadata.EditionDurationPolicy
import com.slukhayka.audiobooks.data.search.SearchIndexNormalize

@Database(
    entities = [
        AchievementEntity::class,
        AchievementFactEntity::class,
        AchievementCounterEntity::class,
        AudiobookEntity::class,
        ListenerCollectionEntity::class,
        ListenerCollectionItemEntity::class,
        SourceEntity::class,
        ChapterEntity::class,
        SourceTrackEntity::class,
        BookmarkEntity::class,
        PlaybackProgressEntity::class,
        ListeningStatEntity::class,
        PlaybackSessionEntity::class,
        PlaybackFailureEntity::class,
        PlaybackEventEntity::class,
        TombstoneEntity::class,
        CorrectionEntity::class,
        SeriesEntity::class,
        SeriesMemberEntity::class,
        UniverseEntity::class,
        EditionSettingsEntity::class,
        WorkEntity::class,
        EditionEntity::class,
        WorkSourceEntity::class,
        LibraryEntryEntity::class,
        HiddenReviewerEntity::class,
        RecommendationPreferenceEntity::class,
        WorkFacetEntity::class,
        WorkSearchFtsEntity::class,
        WorkFacetSeriesEntity::class,
        GenreFacetEntity::class,
        WorkGenreEntity::class,
        GenreAssertionStateEntity::class,
        GenreAssertionEntity::class,
        EditionFacetEntity::class,
        AuthorFacetEntity::class,
        AuthorAliasEntity::class,
        PersonBookmarkEntity::class,
        FeedSnapshotEntity::class,
        PopularityAssertionEntity::class,
        EmbeddingVectorEntity::class,
        SubmissionStateEntity::class,
        ReadthroughEntity::class,
        FriendshipStateEntity::class,
        BlockEntity::class,
    ],
    version = 59,
    exportSchema = true
)
abstract class AudiobookDatabase : RoomDatabase() {
    abstract fun achievementDao(): AchievementDao

    abstract fun audiobookDao(): AudiobookDao

    abstract fun listenerCollectionsDao(): ListenerCollectionsDao

    /** #916 — the social layer's local facts (friendship state, blocks). */
    abstract fun socialDao(): SocialDao

    companion object {
        /**
         * The production file name — the listener's library lives here. A
         * device test that wiped it once (see [databaseNameOverride]) must
         * never be able to do so again.
         */
        private const val DEFAULT_DATABASE_NAME = "read4_audiobook_database"

        /**
         * Instrumented tests point the app at their OWN database file. The
         * test runner sets this before the first open, so a test that seeds
         * fixtures and calls `clearAllTables()` wipes its own scratch file
         * and can never touch the listener's library. Null in production;
         * set-once seam, not a runtime switch.
         */
        @Volatile
        @VisibleForTesting
        internal var databaseNameOverride: String? = null

        @Volatile
        private var INSTANCE: AudiobookDatabase? = null

        fun getDatabase(context: Context): AudiobookDatabase {
            return INSTANCE ?: synchronized(this) {
                val instance = Room.databaseBuilder(
                    context.applicationContext,
                    AudiobookDatabase::class.java,
                    databaseNameOverride ?: DEFAULT_DATABASE_NAME
                )
                    // Schema v4: indices on every FK column queried via
                    // `WHERE bookId = :bookId` (audit CRITICAL PERF-004 --
                    // full table scans as the library grows).
                    // Schema v8 (wayfinder #47): a user's library must survive
                    // upgrades, so a schema change fails loudly at runtime
                    // instead of silently dropping the database.
                    .addMigrations(
                        MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7, MIGRATION_7_8, MIGRATION_8_9, MIGRATION_9_10, MIGRATION_10_11, MIGRATION_11_12, MIGRATION_12_13, MIGRATION_13_14, MIGRATION_14_15, MIGRATION_15_16, MIGRATION_16_17, MIGRATION_17_18, MIGRATION_18_19, MIGRATION_19_20, MIGRATION_20_21, MIGRATION_21_22, MIGRATION_22_23, MIGRATION_23_24, MIGRATION_24_25, MIGRATION_25_26, MIGRATION_26_27, MIGRATION_27_28, MIGRATION_28_29, MIGRATION_29_30, MIGRATION_30_31, MIGRATION_31_32, MIGRATION_32_33, MIGRATION_33_34, MIGRATION_34_35, MIGRATION_35_36, MIGRATION_36_37, MIGRATION_37_38, MIGRATION_38_39, MIGRATION_39_40, MIGRATION_40_41, MIGRATION_41_42, MIGRATION_42_43, MIGRATION_43_44, MIGRATION_44_45, MIGRATION_45_46, MIGRATION_46_47, MIGRATION_47_48, MIGRATION_48_49, MIGRATION_49_50, MIGRATION_50_51, MIGRATION_51_52, MIGRATION_52_53, MIGRATION_53_54, MIGRATION_54_55, MIGRATION_55_56, MIGRATION_56_57, MIGRATION_57_58, MIGRATION_58_59,)
                    .build()
                INSTANCE = instance
                instance
            }
        }

        /** #699: private local facts and awards, without reconstructing history. */
        internal val MIGRATION_50_51 = object : Migration(50, 51) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS achievements (id TEXT NOT NULL PRIMARY KEY, earnedAt INTEGER NOT NULL, seenAt INTEGER)")
                db.execSQL("CREATE TABLE IF NOT EXISTS achievement_facts (`key` TEXT NOT NULL PRIMARY KEY, observedAt INTEGER NOT NULL)")
                db.execSQL("ALTER TABLE listening_stats ADD COLUMN verifiedListenedMillis INTEGER NOT NULL DEFAULT 0")
            }
        }

        /**
         * #704 (T6) — the showcase column. Nullable with no default: an award
         * nobody pinned is simply not on the showcase, and existing rows must
         * not be guessed onto it.
         */
        internal val MIGRATION_51_52 = object : Migration(51, 52) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE achievements ADD COLUMN pinnedAt INTEGER")
            }
        }

        /**
         * #702 (T4, зріз 2) — жанровий словник вивчив сім полиць, які джерела
         * вже заявляють (жахи, пригоди, біографії, саморозвиток, історична
         * проза, дитяча література, любовні романи). Текст, записаний у базу
         * ДО цього, лежить хешем від власного написання, тож нагорода
         * «10 книг у жанрі» не побачила б реальних заяв, хоча вони є.
         *
         * Єдине, що рядок зберіг дослівно, — сама заява
         * (`genre_assertions.rawText`), тож ідентичність перевиводиться з неї,
         * тим самим правилом, яким пише `LocalFacetWriter`, а не другою копією
         * старого словника.
         *
         * Міграція лише даних: схема не змінюється. Повторний прогін
         * ідемпотентний — вдруге всі рядки вже канонічні й не рухаються.
         */
        internal val MIGRATION_52_53 = object : Migration(52, 53) {
            override fun migrate(db: SupportSQLiteDatabase) = renormalizeGenreClaims(db)
        }

        /**
         * #1173 (T9) — шар вимірів: три колонки за днями, таблиця сеансів і
         * таблиця лічильників.
         *
         * Лише додавання. Три колонки стартують із нуля: минуле ніхто не
         * спостерігав із позначкою джерела, тож виводити її з наявних чисел
         * було б вигадуванням (ADR-0014). Сеансів і лічильників у старій базі
         * немає за визначенням — обидві таблиці порожні.
         *
         * Повторний прогін: DDL ідемпотентним бути не може, і не мусить —
         * Room виконує 53→54 рівно раз, бо після неї `user_version` = 54.
         */
        internal val MIGRATION_53_54 = object : Migration(53, 54) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE listening_stats ADD COLUMN offlineListenedMillis INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE listening_stats ADD COLUMN castListenedMillis INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE listening_stats ADD COLUMN nightListenedMillis INTEGER NOT NULL DEFAULT 0")
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS playback_sessions (" +
                        "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `startedAt` INTEGER NOT NULL, " +
                        "`endedAt` INTEGER NOT NULL, `verifiedMillis` INTEGER NOT NULL, " +
                        "`offlineMillis` INTEGER NOT NULL, `castMillis` INTEGER NOT NULL)"
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS achievement_counters (" +
                        "`key` TEXT NOT NULL, `count` INTEGER NOT NULL, PRIMARY KEY(`key`))"
                )
            }
        }

        /**
         * ПОВЕРНЕННЯ ДАНИХ КОРИСТУВАЧА ПІСЛЯ ОНОВЛЕННЯ (регресія v1.6).
         *
         * ЩО СТАЛОСЯ. `v1.6` додав до запитів бібліотеки й ачівок фільтр
         * `origin IN ('EXPLICIT_SAVE','EXPLICIT_IMPORT')`. Рядки, які міграція
         * раніше чесно позначила `UNKNOWN`, і автоматичні `AUTO_SEED` /
         * `CATALOG_SYNC` / `TECHNICAL_OPEN` через це ЗНИКЛИ з очей: бібліотека
         * спорожніла, ачівки почали рахуватись заново, хоч дані лежали в базі.
         *
         * ЧОМУ ЦЕ НЕ ЗДОГАДКА. ADR-0047 §2 сам називає явною дією слухача
         * «збереження, свідомий імпорт, АБО ФАКТИЧНО РОЗПОЧАТЕ ПРОСЛУХОВУВАННЯ».
         * Рядок із доказом реального прослуховування (є прогрес або позначка
         * останнього прослуховування) МУСИТЬ бути особистим — це застосування
         * власного правила ADR, а не переписування факту навмання.
         *
         * ЧОГО НЕ РОБИТЬ. Не чіпає рядки без жодного доказу: вони лишаються
         * `UNKNOWN` і, як задумано, чекають у «Імпортоване». Не вигадує
         * прослуховування, якого не було.
         */
        internal val MIGRATION_54_55 = object : Migration(54, 55) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    UPDATE library_entries
                       SET origin = 'EXPLICIT_SAVE'
                     WHERE origin NOT IN ('EXPLICIT_SAVE', 'EXPLICIT_IMPORT')
                       AND (
                             isFavorite = 1
                             OR id IN (
                                 SELECT a.id FROM audiobooks a
                                   JOIN editions e ON e.workId = a.id
                                   JOIN playback_progress pp ON pp.editionId = e.id
                                  WHERE pp.currentPositionSeconds > 0
                                     OR pp.lastListenedAt > 0
                             )
                       )
                    """.trimIndent()
                )
            }
        }

        // Work-level YouTube Editions need a Source to prove ownership. Only
        // progress for this entry can disambiguate multiple owned renditions.
        private const val AUDIO_EVIDENCE =
            "FROM library_entries e LEFT JOIN editions ed ON ed.id = (" +
                "SELECT candidate.id FROM editions candidate " +
                "LEFT JOIN playback_progress played ON played.editionId = candidate.id AND played.bookId = e.id " +
                "WHERE (candidate.workId = e.id OR (candidate.workId = e.workId AND EXISTS (" +
                "SELECT 1 FROM sources s WHERE s.bookId = e.id AND s.editionId = candidate.id))) " +
                "AND (played.editionId IS NOT NULL OR NOT EXISTS (" +
                "SELECT 1 FROM editions other WHERE other.id <> candidate.id AND " +
                "(other.workId = e.id OR (other.workId = e.workId AND EXISTS (" +
                "SELECT 1 FROM sources s WHERE s.bookId = e.id AND s.editionId = other.id))))) " +
                "ORDER BY played.lastListenedAt DESC, candidate.id LIMIT 1) " +
                "LEFT JOIN playback_progress p ON p.editionId = ed.id AND p.bookId = e.id"

        internal val MIGRATION_58_59 = object : Migration(58, 59) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // Only the old deterministic backfill wrote the entry id as
                // the edition. Preserve later decisions and journal entries.
                db.query("SELECT e.id, ed.id, p.isCompleted, p.lastListenedAt " + AUDIO_EVIDENCE).use { rows ->
                    while (rows.moveToNext()) {
                        val entry = rows.getString(0)
                        val completed = !rows.isNull(2) && rows.getInt(2) == 1
                        val evidence = when {
                            completed -> "FINISHED"
                            !rows.isNull(2) -> "IN_PROGRESS"
                            else -> "PLANNED"
                        }
                        db.execSQL(
                            "UPDATE readthroughs SET editionId = ?, " +
                                "state = CASE WHEN state = 'PLANNED' AND journalJson = '[]' THEN ? ELSE state END, " +
                                "finishedAt = CASE WHEN state = 'PLANNED' AND journalJson = '[]' THEN ? ELSE finishedAt END " +
                                "WHERE id = ? AND libraryEntryId = ? AND editionId = ? AND format = 'AUDIO'",
                            arrayOf(rows.getString(1), evidence, if (completed) rows.getLong(3) else null,
                                "rt-audio-$entry", entry, entry)
                        )
                    }
                }
            }
        }

        internal val MIGRATION_57_58 = object : Migration(57, 58) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE work_sources ADD COLUMN editionId TEXT")
                db.execSQL("ALTER TABLE work_sources ADD COLUMN editionEvidenceConflict INTEGER NOT NULL DEFAULT 0")
            }
        }

        internal val MIGRATION_56_57 = object : Migration(56, 57) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE work_sources ADD COLUMN catalogDescription TEXT")
            }
        }

        /**
         * #1465 — a library saved before `origin` existed came back as ONE book out of 211.
         *
         * `MIGRATION_54_55` promoted only rows with listening evidence, so a book the user
         * added and never played kept `origin = 'UNKNOWN'` and stayed hidden behind the
         * library predicate `origin IN ('EXPLICIT_SAVE','EXPLICIT_IMPORT')`.
         *
         * Before v47 there was no way to add a `library_entries` row except by an explicit
         * user action, so `UNKNOWN` on those rows does not mean "unknown origin" — it means
         * "the column did not exist yet". Promote exactly those rows.
         *
         * Rows whose origin is a known automatic one (`AUTO_SEED`, `CATALOG_SYNC`,
         * `TECHNICAL_OPEN`) are deliberately untouched: they are not `UNKNOWN`, and
         * promoting them would put generated rows into «Мої книги».
         */
        internal val MIGRATION_55_56 = object : Migration(55, 56) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    UPDATE library_entries
                       SET origin = 'EXPLICIT_SAVE'
                     WHERE origin = 'UNKNOWN'
                    """.trimIndent()
                )
            }
        }

        /**
         * Public for the migration acceptance test; replay is idempotent.
         *
         * A row whose claim text nothing kept (`genre_assertions` has no row)
         * stays exactly as it is: guessing its genre from a hash would be
         * inventing data (ADR-0014).
         */
        internal fun renormalizeGenreClaims(db: SupportSQLiteDatabase) {
            val moves = linkedMapOf<String, NormalizedGenre>()
            db.query("SELECT DISTINCT rawText FROM genre_assertions").use { cursor ->
                while (cursor.moveToNext()) {
                    GenreIdentity.claimIdentities(cursor.getString(0)).forEach { claim ->
                        if (claim.priorHashedId != claim.genre.id) moves[claim.priorHashedId] = claim.genre
                    }
                }
            }
            if (moves.isEmpty()) return
            moves.values.distinctBy { it.id }.forEach { genre ->
                db.execSQL(
                    "INSERT OR IGNORE INTO genre_facets (id, displayName, normalizedName) VALUES (?, ?, ?)",
                    arrayOf(genre.id, genre.label, FacetIdentity.normalizedText(genre.label).orEmpty())
                )
            }
            moves.forEach { (previousId, genre) ->
                // Той самий твір може вже мати канонічний рядок (джерело
                // оновилося пізніше): тоді ключ відхиляє UPDATE, а залишок
                // дубліката прибирає DELETE нижче — заява лишається порахована
                // рівно один раз.
                db.execSQL("UPDATE OR IGNORE work_genres SET genreId = ? WHERE genreId = ?", arrayOf(genre.id, previousId))
                db.execSQL("DELETE FROM work_genres WHERE genreId = ?", arrayOf(previousId))
                db.execSQL("UPDATE genre_assertions SET genreId = ? WHERE genreId = ?", arrayOf(genre.id, previousId))
            }
        }

        /** v3 -> v4: add indices matching Room's `index_<table>_<column>` convention. */
        private val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE INDEX IF NOT EXISTS index_chapters_bookId ON chapters(bookId)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_bookmarks_bookId ON bookmarks(bookId)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_playback_progress_bookId ON playback_progress(bookId)")
            }
        }

        /** v4 -> v5: add the 4read series (cycle) metadata columns (spec-9 T1). */
        private val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE audiobooks ADD COLUMN seriesTitle TEXT")
                db.execSQL("ALTER TABLE audiobooks ADD COLUMN seriesUrl TEXT")
                db.execSQL("ALTER TABLE audiobooks ADD COLUMN seriesIndex INTEGER")
            }
        }

        /**
         * v5 -> v6 (wayfinder #26 + #25): per-book playback speed on
         * audiobooks, and the last-pause timestamp that drives the smart
         * rewind on playback_progress. Both columns are nullable; both are
         * written by new code paths only. Internal (not private) so the JVM
         * test suite can verify the upgrade path against a real v5 database.
         */
        internal val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE audiobooks ADD COLUMN preferredSpeed REAL")
                db.execSQL("ALTER TABLE playback_progress ADD COLUMN lastPausedAtEpochMs INTEGER")
            }
        }

        /**
         * v6 -> v7 (wayfinder #39): the "recently added" sort needs a
         * creation stamp on audiobooks. Existing rows get the migration-run
         * time so the library is never empty-handed; new imports stamp their
         * own insert time via the entity default. Internal (not private) so
         * the JVM test suite can verify the upgrade path.
         */
        internal val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE audiobooks ADD COLUMN createdAt INTEGER NOT NULL DEFAULT 0")
                db.execSQL("UPDATE audiobooks SET createdAt = (strftime('%s','now') * 1000)")
            }
        }

        /**
         * v7 -> v8 (wayfinder #47/#48/#52 + spec-10 T2, merged in one step —
         * the parallel branches both picked v8). Additive changes only:
         * `audiobooks.sourceTreeUri` (persisted SAF grants, #48),
         * `audiobooks.mergeKey` + the `sources` table (multi-source catalog,
         * spec-10 T2), `chapters.contentHash` (SHA-256 import dedupe, #48),
         * the durable `playback_failures` ledger (#52), and the
         * `playback_progress` PK widened to (bookId, sourceKey) so listening
         * state is isolated per source (ADR-0001). Existing progress rows
         * migrate with sourceKey '' (the book's primary source). Internal
         * (not private) so the JVM test suite can verify the upgrade path
         * against a real v7 database.
         */
        internal val MIGRATION_7_8 = object : Migration(7, 8) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // #48: SAF tree URI of the local folder, for future rescans.
                db.execSQL("ALTER TABLE audiobooks ADD COLUMN sourceTreeUri TEXT")
                // spec-10 T2: Work-level dedup key; '' for pre-existing rows.
                db.execSQL("ALTER TABLE audiobooks ADD COLUMN mergeKey TEXT NOT NULL DEFAULT ''")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_audiobooks_mergeKey ON audiobooks(mergeKey)")
                // #48: SHA-256 content hash of copied local files.
                db.execSQL("ALTER TABLE chapters ADD COLUMN contentHash TEXT")
                // spec-10 T2: one row per playable source of a Work.
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS sources (" +
                        "id TEXT NOT NULL, " +
                        "bookId TEXT NOT NULL, " +
                        "type TEXT NOT NULL, " +
                        "url TEXT NOT NULL, " +
                        "streamOnly INTEGER NOT NULL DEFAULT 0, " +
                        "addedAt INTEGER NOT NULL DEFAULT 0, " +
                        "PRIMARY KEY(id))"
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS index_sources_bookId ON sources(bookId)")
                // #52: durable playback-failure ledger.
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS playback_failures (
                        id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        timestamp INTEGER NOT NULL,
                        bookId TEXT NOT NULL,
                        chapterIndex INTEGER NOT NULL,
                        errorCodeName TEXT NOT NULL,
                        streamUrl TEXT NOT NULL,
                        audioEngineMode TEXT NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS index_playback_failures_bookId ON playback_failures(bookId)")
                // spec-10 T2: widen playback_progress PK to (bookId, sourceKey).
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS playback_progress_new (" +
                        "bookId TEXT NOT NULL, " +
                        "sourceKey TEXT NOT NULL, " +
                        "currentChapterIndex INTEGER NOT NULL, " +
                        "currentPositionSeconds INTEGER NOT NULL, " +
                        "lastListenedAt INTEGER NOT NULL, " +
                        "isCompleted INTEGER NOT NULL, " +
                        "lastPausedAtEpochMs INTEGER, " +
                        "PRIMARY KEY(bookId, sourceKey))"
                )
                db.execSQL(
                    "INSERT INTO playback_progress_new (bookId, sourceKey, currentChapterIndex, " +
                        "currentPositionSeconds, lastListenedAt, isCompleted, lastPausedAtEpochMs) " +
                        "SELECT bookId, '', currentChapterIndex, currentPositionSeconds, " +
                        "lastListenedAt, isCompleted, lastPausedAtEpochMs FROM playback_progress"
                )
                db.execSQL("DROP TABLE playback_progress")
                db.execSQL("ALTER TABLE playback_progress_new RENAME TO playback_progress")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_playback_progress_bookId ON playback_progress(bookId)")
            }
        }

        /**
         * v8 -> v9 (spec-16, wayfinder #53): the capped append-only playback
         * event log. Additive only — one new table, no existing table is
         * touched, so every v8 row survives untouched. Internal (not private)
         * so the JVM test suite can verify the upgrade path against a real v8
         * database.
         */
        internal val MIGRATION_8_9 = object : Migration(8, 9) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS playback_events (" +
                        "id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "bookId TEXT NOT NULL, " +
                        "sourceKey TEXT NOT NULL DEFAULT '', " +
                        "kind TEXT NOT NULL, " +
                        "chapterIndex INTEGER NOT NULL DEFAULT 0, " +
                        "positionSeconds INTEGER NOT NULL DEFAULT 0, " +
                        "fromPositionSeconds INTEGER, " +
                        "timestamp INTEGER NOT NULL, " +
                        "deviceId TEXT NOT NULL DEFAULT '')"
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS index_playback_events_bookId ON playback_events(bookId)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_playback_events_sourceKey ON playback_events(sourceKey)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_playback_events_timestamp ON playback_events(timestamp)")
            }
        }

        /**
         * v9 -> v10 (wayfinder #42): the re-scan fingerprint of a local
         * source. Additive only — one nullable column on `sources`, no
         * existing row is touched, so every v9 row survives untouched.
         */
        internal val MIGRATION_9_10 = object : Migration(9, 10) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE sources ADD COLUMN lastScanFingerprint TEXT")
            }
        }

        /**
         * v10 -> v11 (wayfinder #55 Q8, stage-2 S1): the durable tombstone
         * table. Additive only — one new table, no existing table is touched,
         * so every v10 row survives untouched. The in-memory
         * `deletedCatalogBookIds` set becomes this table: a deleted book stays
         * deleted across restarts until the user explicitly imports it again.
         */
        internal val MIGRATION_10_11 = object : Migration(10, 11) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS tombstones (" +
                        "bookId TEXT NOT NULL, " +
                        "deletedAt INTEGER NOT NULL, " +
                        "PRIMARY KEY(bookId))"
                )
            }
        }

        /**
         * v11 -> v12 (stage-2 S1, the unified-library identity & memory
         * bump): additive only — nullable identity columns and new tables,
         * no existing row is touched. Carries the #55 Q2 work/edition ids
         * (back-filled: `workId` = `mergeKey`, `chapters.editionId` =
         * `bookId` for legacy rows), the #54 Q9 `corrections` memory, the
         * #57 Q1 `series` + `series_members` membership, the #60 Q2
         * `edition_settings`, and the #61 Q1 `playback_failures.category`
         * column (null until the S7 classifier lands).
         */
        internal val MIGRATION_11_12 = object : Migration(11, 12) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // #55 Q2: Work id pinned to the merge key. Rows without a key
                // (pre-spec-10 imports) stay null until re-import.
                db.execSQL("ALTER TABLE audiobooks ADD COLUMN workId TEXT")
                db.execSQL("UPDATE audiobooks SET workId = mergeKey WHERE workId IS NULL AND mergeKey != ''")
                // #55 Q2: Edition id on chapters — legacy rows had one edition
                // per book, so their edition is the book row itself.
                db.execSQL("ALTER TABLE chapters ADD COLUMN editionId TEXT")
                db.execSQL("UPDATE chapters SET editionId = bookId WHERE editionId IS NULL")
                // #61 Q1: diagnosability bucket; null until the classifier (S7).
                db.execSQL("ALTER TABLE playback_failures ADD COLUMN category TEXT")
                // #54 Q9: synced correction memory (merge/split/never-match/field).
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS corrections (" +
                        "mergeKey TEXT NOT NULL, " +
                        "kind TEXT NOT NULL, " +
                        "value TEXT NOT NULL DEFAULT '', " +
                        "origin TEXT NOT NULL DEFAULT 'USER_MADE', " +
                        "updatedAt INTEGER NOT NULL, " +
                        "updatedBy TEXT NOT NULL DEFAULT '', " +
                        "PRIMARY KEY(mergeKey, kind, value))"
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS index_corrections_mergeKey ON corrections(mergeKey)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_corrections_updatedAt ON corrections(updatedAt)")
                // #57 Q1: series + ordered membership.
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS series (" +
                        "id TEXT NOT NULL, " +
                        "title TEXT NOT NULL, " +
                        "url TEXT, " +
                        "PRIMARY KEY(id))"
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS series_members (" +
                        "workId TEXT NOT NULL, " +
                        "seriesId TEXT NOT NULL, " +
                        "position INTEGER NOT NULL, " +
                        "PRIMARY KEY(workId, seriesId))"
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS index_series_members_seriesId ON series_members(seriesId)")
                // #60 Q2: per-edition playback settings, experimental toggles OFF.
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS edition_settings (" +
                        "bookId TEXT NOT NULL, " +
                        "sourceKey TEXT NOT NULL DEFAULT '', " +
                        "rewindSeconds INTEGER, " +
                        "sleepTimerDefaultSeconds INTEGER, " +
                        "volumeBoostEnabled INTEGER NOT NULL DEFAULT 0, " +
                        "silenceSkipEnabled INTEGER NOT NULL DEFAULT 0, " +
                        "updatedAt INTEGER NOT NULL, " +
                        "PRIMARY KEY(bookId, sourceKey))"
                )
            }
        }

        /**
         * v12 -> v13 (spec-23 T1): the persisted browse catalogue. Additive
         * only — two new tables, no existing table is touched, so every v12
         * row (audiobooks, chapters, progress, downloads, tombstones) survives
         * untouched. The `works` table is one row per book identity keyed by
         * the normalized MergeKey (dedup happens on the write path —
         * merge-on-write — never a blank-key collision, so `mergeKey` is a
         * plain index, not UNIQUE); `editions` is one row per source carrying
         * a Work, with a deterministic id (`<workId>|<sourceId>|<url-hash>`)
         * so re-hydration is idempotent. Internal (not private) so the JVM
         * test suite can verify the upgrade path against a real v12 database.
         */
        internal val MIGRATION_12_13 = object : Migration(12, 13) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS works (" +
                        "id TEXT NOT NULL, " +
                        "mergeKey TEXT NOT NULL, " +
                        "title TEXT NOT NULL, " +
                        "author TEXT NOT NULL, " +
                        "narrator TEXT NOT NULL DEFAULT '', " +
                        "seriesTitle TEXT, " +
                        "seriesIndex INTEGER, " +
                        "coverImageUrl TEXT, " +
                        "addedAt INTEGER NOT NULL, " +
                        "PRIMARY KEY(id))"
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS index_works_mergeKey ON works(mergeKey)")
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS editions (" +
                        "id TEXT NOT NULL, " +
                        "workId TEXT NOT NULL, " +
                        "sourceId TEXT NOT NULL, " +
                        "sourceUrl TEXT NOT NULL, " +
                        "streamOnly INTEGER NOT NULL DEFAULT 0, " +
                        "coverImageUrl TEXT, " +
                        "durationSeconds INTEGER, " +
                        "addedAt INTEGER NOT NULL, " +
                        "PRIMARY KEY(id), " +
                        "FOREIGN KEY(workId) REFERENCES works(id) ON DELETE CASCADE)"
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS index_editions_workId ON editions(workId)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_editions_sourceId ON editions(sourceId)")
            }
        }

        /**
         * v13 -> v14 (ADR-0007 — Editions own Chapters, Sources own tracks):
         * the domain split of the library identity. The spec-23 catalogue
         * `editions` table is renamed to `work_sources` (its row is one
         * SOURCE carrying a Work, not a rendition); a new domain `editions`
         * table is created with exactly one row per existing book (id =
         * deterministic sha256 of (mergeKey|language), computed in Kotlin so
         * the migration agrees with every future write); `chapters` drop the
         * physical playback columns (they move to the new `source_tracks`
         * table, one row per (chapter, source of its book)) and re-point
         * `editionId` at the domain edition; `sources` re-parent to
         * `editionId` with ids recomputed as `$type-$editionId`; progress is
         * re-keyed to `editionId` (per book keep the latest row, drop the
         * sourceKey shadows); bookmarks gain `editionId`. The bookId columns
         * are KEPT during this expand step (they contract in a later
         * ticket) — minSdk 24 forbids DROP COLUMN on the chapters table, so
         * chapters are rebuilt instead. Internal (not private) so the JVM
         * test suite can verify the upgrade path against a real v13 database.
         */
        internal val MIGRATION_13_14 = object : Migration(13, 14) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // ADR-0007: the spec-23 catalogue row is one SOURCE carrying a
                // Work, not a domain Edition — rename the table and recreate
                // its indices under the Room-expected names.
                db.execSQL("ALTER TABLE editions RENAME TO work_sources")
                db.execSQL("DROP INDEX IF EXISTS index_editions_workId")
                db.execSQL("DROP INDEX IF EXISTS index_editions_sourceId")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_work_sources_workId ON work_sources(workId)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_work_sources_sourceId ON work_sources(sourceId)")

                // The domain editions table: one rendition per book. The id is
                // computed in Kotlin (deterministic sha256 of (mergeKey|
                // language)) so the migration and every future write agree.
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS editions (" +
                        "id TEXT NOT NULL, " +
                        "workId TEXT NOT NULL, " +
                        "language TEXT NOT NULL DEFAULT '', " +
                        "narrator TEXT NOT NULL DEFAULT '', " +
                        "totalChapters INTEGER NOT NULL DEFAULT 0, " +
                        "totalDurationSeconds INTEGER NOT NULL DEFAULT 0, " +
                        "PRIMARY KEY(id))"
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS index_editions_workId ON editions(workId)")
                db.query("SELECT id, mergeKey, narrator, totalChapters, totalDurationSeconds FROM audiobooks").use { cursor ->
                    while (cursor.moveToNext()) {
                        val bookId = cursor.getString(0)
                        val mergeKey = cursor.getString(1) ?: ""
                        val narrator = cursor.getString(2) ?: ""
                        val totalChapters = cursor.getInt(3)
                        val totalDuration = cursor.getLong(4)
                        db.execSQL(
                            "INSERT INTO editions (id, workId, language, narrator, totalChapters, " +
                                "totalDurationSeconds) VALUES (?, ?, '', ?, ?, ?)",
                            // The v13→v14-era formula (narrator inside the mergeKey):
                            // the v16 migration remaps these ids to the ADR-0010
                            // formula (narrator as a separate hash input).
                            arrayOf(com.slukhayka.audiobooks.data.EditionId.forBookLegacy(mergeKey, bookId), bookId, narrator, totalChapters, totalDuration)
                        )
                    }
                }

                // Sources re-parent to editionId; ids recomputed
                // deterministically as $type-$editionId (same-type collisions
                // get a numeric suffix, ordered by addedAt).
                db.execSQL("ALTER TABLE sources ADD COLUMN editionId TEXT")
                db.execSQL(
                    "UPDATE sources SET editionId = (SELECT e.id FROM editions e WHERE e.workId = sources.bookId LIMIT 1)"
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS index_sources_editionId ON sources(editionId)")
                val idByOld = LinkedHashMap<String, String>()
                val usedIds = HashSet<String>()
                db.query("SELECT id, type, editionId FROM sources ORDER BY bookId ASC, addedAt ASC, id ASC").use { cursor ->
                    while (cursor.moveToNext()) {
                        val oldId = cursor.getString(0)
                        val type = cursor.getString(1) ?: "unknown"
                        val editionId = cursor.getString(2) ?: continue
                        var candidate = "$type-$editionId"
                        var n = 2
                        while (!usedIds.add(candidate)) {
                            candidate = "$type-$editionId-$n"
                            n++
                        }
                        idByOld[oldId] = candidate
                    }
                }
                for ((old, new) in idByOld) {
                    db.execSQL("UPDATE sources SET id = ? WHERE id = ?", arrayOf(new, old))
                }

                // source_tracks: one row per (chapter, source of the chapter's
                // book), carrying the physical playback data that leaves the
                // chapter rows below.
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS source_tracks (" +
                        "id TEXT NOT NULL, " +
                        "sourceId TEXT NOT NULL, " +
                        "trackIndex INTEGER NOT NULL, " +
                        "url TEXT NOT NULL, " +
                        "localFilePath TEXT, " +
                        "contentHash TEXT, " +
                        "isDownloaded INTEGER NOT NULL DEFAULT 0, " +
                        "PRIMARY KEY(id))"
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS index_source_tracks_sourceId ON source_tracks(sourceId)")
                db.query("SELECT id, bookId FROM sources ORDER BY bookId ASC, id ASC").use { cursor ->
                    while (cursor.moveToNext()) {
                        val sourceId = cursor.getString(0)
                        val bookId = cursor.getString(1)
                        db.query(
                            "SELECT chapterIndex, streamUrl, localFilePath, contentHash, isDownloaded " +
                                "FROM chapters WHERE bookId = ? ORDER BY chapterIndex ASC",
                            arrayOf(bookId)
                        ).use { chapters ->
                            while (chapters.moveToNext()) {
                                val index = chapters.getInt(0)
                                val url = chapters.getString(1)
                                val localPath = chapters.getString(2)
                                val hash = chapters.getString(3)
                                val isDownloaded = chapters.getInt(4)
                                db.execSQL(
                                    "INSERT INTO source_tracks (id, sourceId, trackIndex, url, " +
                                        "localFilePath, contentHash, isDownloaded) VALUES (?, ?, ?, ?, ?, ?, ?)",
                                    arrayOf("${sourceId}_tr_${index + 1}", sourceId, index, url, localPath, hash, isDownloaded)
                                )
                            }
                        }
                    }
                }

                // Chapters: drop the physical playback columns (they moved to
                // source_tracks) and re-point editionId at the domain edition.
                // Rebuilt (not DROP COLUMN) for minSdk 24 compatibility.
                db.execSQL(
                    "CREATE TABLE chapters_new (" +
                        "id TEXT NOT NULL, " +
                        "bookId TEXT NOT NULL, " +
                        "chapterIndex INTEGER NOT NULL, " +
                        "title TEXT NOT NULL, " +
                        "durationSeconds INTEGER NOT NULL, " +
                        "editionId TEXT, " +
                        "PRIMARY KEY(id))"
                )
                db.execSQL(
                    "INSERT INTO chapters_new (id, bookId, chapterIndex, title, durationSeconds, editionId) " +
                        "SELECT c.id, c.bookId, c.chapterIndex, c.title, c.durationSeconds, e.id " +
                        "FROM chapters c LEFT JOIN editions e ON e.workId = c.bookId"
                )
                db.execSQL("DROP TABLE chapters")
                db.execSQL("ALTER TABLE chapters_new RENAME TO chapters")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_chapters_bookId ON chapters(bookId)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_chapters_editionId ON chapters(editionId)")

                // playback_progress re-keys to editionId: per book keep the row
                // with the latest lastListenedAt (rowid tiebreak), drop the
                // other sourceKey shadows. lastPausedAtEpochMs migrates with
                // it (Smart Rewind rides along).
                db.execSQL(
                    "CREATE TABLE playback_progress_new (" +
                        "editionId TEXT NOT NULL, " +
                        "bookId TEXT NOT NULL, " +
                        "currentChapterIndex INTEGER NOT NULL, " +
                        "currentPositionSeconds INTEGER NOT NULL, " +
                        "lastListenedAt INTEGER NOT NULL, " +
                        "isCompleted INTEGER NOT NULL, " +
                        "lastPausedAtEpochMs INTEGER, " +
                        "PRIMARY KEY(editionId))"
                )
                db.execSQL(
                    "INSERT INTO playback_progress_new (editionId, bookId, currentChapterIndex, " +
                        "currentPositionSeconds, lastListenedAt, isCompleted, lastPausedAtEpochMs) " +
                        "SELECT e.id, p.bookId, p.currentChapterIndex, p.currentPositionSeconds, " +
                        "p.lastListenedAt, p.isCompleted, p.lastPausedAtEpochMs " +
                        "FROM playback_progress p JOIN editions e ON e.workId = p.bookId " +
                        "WHERE NOT EXISTS (" +
                        "  SELECT 1 FROM playback_progress p2 " +
                        "  WHERE p2.bookId = p.bookId AND (p2.lastListenedAt > p.lastListenedAt " +
                        "    OR (p2.lastListenedAt = p.lastListenedAt AND p2.rowid > p.rowid)))"
                )
                db.execSQL("DROP TABLE playback_progress")
                db.execSQL("ALTER TABLE playback_progress_new RENAME TO playback_progress")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_playback_progress_bookId ON playback_progress(bookId)")

                // Bookmarks re-key to editionId (bookId kept during expand).
                db.execSQL("ALTER TABLE bookmarks ADD COLUMN editionId TEXT")
                db.execSQL(
                    "UPDATE bookmarks SET editionId = (SELECT e.id FROM editions e WHERE e.workId = bookmarks.bookId LIMIT 1)"
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS index_bookmarks_editionId ON bookmarks(editionId)")
            }
        }

        /**
         * v14 -> v15 (ADR-0009 — the book row splits into Works and Library
         * Entries): expand–contract of `audiobooks`, which used to fuse three
         * concepts in one row. EXPAND: a new `library_entries` table (one row
         * per audiobooks row; isFavorite / createdAt / downloadProgress),
         * `works.seriesUrl` (the series membership signal that lived on
         * audiobooks), and `playback_progress.preferredSpeed` (the per-book
         * speed moves to the Listening State row) — all back-filled from the
         * audiobooks columns they replace, and one Works row per mergeable
         * library book (upserted merge-on-write by the pinned key). CONTRACT:
         * the audiobooks row is rebuilt without the fused columns (mergeKey /
         * series* / workId → Works, isFavorite / createdAt / downloadProgress
         * → Library Entries, preferredSpeed → Listening State); it keeps only
         * the per-row metadata. Blank-key rows (local books, catalogue seeds
         * without a merge key) anchor their entry to the book id itself; a
         * crawled book whose Works row already exists is linked by the same
         * normalized title|author key the catalogue write path uses.
         * Internal (not private) so the JVM test suite can verify the upgrade
         * path against a real v14 database.
         */
        internal val MIGRATION_14_15 = object : Migration(14, 15) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // EXPAND 1 — library_entries: one row per audiobooks row,
                // workId = the pinned Work id for mergeable books, the book's
                // own id otherwise (the blank-key works convention).
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS library_entries (" +
                        "id TEXT NOT NULL, " +
                        "workId TEXT NOT NULL, " +
                        "isFavorite INTEGER NOT NULL DEFAULT 0, " +
                        "createdAt INTEGER NOT NULL DEFAULT 0, " +
                        "downloadProgress REAL NOT NULL DEFAULT 0, " +
                        "PRIMARY KEY(id))"
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS index_library_entries_workId ON library_entries(workId)")
                db.execSQL(
                    "INSERT INTO library_entries (id, workId, isFavorite, createdAt, downloadProgress) " +
                        "SELECT id, COALESCE(NULLIF(mergeKey, ''), id), isFavorite, createdAt, downloadProgress FROM audiobooks"
                )

                // EXPAND 2 — works gains the series URL (the membership
                // signal), and every mergeable library book gets its Works row
                // (upserted merge-on-write by the pinned key; an existing
                // spec-23 row keeps its identity and only gains the series
                // fields it is missing).
                db.execSQL("ALTER TABLE works ADD COLUMN seriesUrl TEXT")
                db.query(
                    "SELECT id, mergeKey, title, author, narrator, seriesTitle, seriesUrl, seriesIndex, coverImageUrl, createdAt " +
                        "FROM audiobooks ORDER BY id ASC"
                ).use { cursor ->
                    while (cursor.moveToNext()) {
                        val bookId = cursor.getString(0)
                        val mergeKey = cursor.getString(1) ?: ""
                        if (mergeKey.isBlank()) continue
                        db.execSQL(
                            "INSERT OR IGNORE INTO works (id, mergeKey, title, author, narrator, seriesTitle, seriesUrl, seriesIndex, coverImageUrl, addedAt) " +
                                "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                            arrayOf(
                                mergeKey, mergeKey,
                                cursor.getString(2) ?: "", cursor.getString(3) ?: "", cursor.getString(4) ?: "",
                                cursor.getString(5), cursor.getString(6),
                                cursor.getInt(7).takeIf { !cursor.isNull(7) },
                                cursor.getString(8),
                                cursor.getLong(9)
                            )
                        )
                        db.execSQL(
                            "UPDATE works SET seriesUrl = COALESCE(?, seriesUrl), " +
                                "seriesTitle = COALESCE(?, seriesTitle), seriesIndex = COALESCE(?, seriesIndex) " +
                                "WHERE id = ?",
                            arrayOf(cursor.getString(6), cursor.getString(5), cursor.getInt(7).takeIf { !cursor.isNull(7) }, mergeKey)
                        )
                    }
                }
                // Blank-key rows: a crawled book whose Works row already
                // exists (spec-23 wrote it under the normalized title|author
                // key) is linked by that same key, and the row gains any
                // series fields the audiobooks row carried. Everything else
                // re-links on the next catalogue sync.
                db.query(
                    "SELECT id, title, author, seriesTitle, seriesUrl, seriesIndex FROM audiobooks ORDER BY id ASC"
                ).use { cursor ->
                    while (cursor.moveToNext()) {
                        val bookId = cursor.getString(0)
                        val title = cursor.getString(1) ?: ""
                        val author = cursor.getString(2) ?: ""
                        val key = com.slukhayka.audiobooks.data.merge.MergeKey.keyFor(title, author)
                        if (key.isBlank()) continue
                        // Only re-anchor when the Works row for that key
                        // actually exists — a blank-key book with a generic
                        // author must never be pointed at a phantom Work.
                        // (The entry still points at itself when the book had
                        // no pinned merge key.)
                        db.execSQL(
                            "UPDATE library_entries SET workId = ? WHERE id = ? AND workId = ? " +
                                "AND EXISTS (SELECT 1 FROM works WHERE works.id = ?)",
                            arrayOf(key, bookId, bookId, key)
                        )
                        db.execSQL(
                            "UPDATE works SET seriesUrl = COALESCE(?, seriesUrl), " +
                                "seriesTitle = COALESCE(?, seriesTitle), seriesIndex = COALESCE(?, seriesIndex) " +
                                "WHERE id = ?",
                            arrayOf(
                                // Columns: id(0), title(1), author(2),
                                // seriesTitle(3), seriesUrl(4), seriesIndex(5).
                                cursor.getString(4),
                                cursor.getString(3),
                                cursor.getInt(5).takeIf { !cursor.isNull(5) },
                                key
                            )
                        )
                    }
                }

                // EXPAND 3 — the preferred speed moves to the Listening State
                // row (playback_progress, keyed by the Edition). Back-filled
                // BEFORE the audiobooks rebuild drops the old column.
                db.execSQL("ALTER TABLE playback_progress ADD COLUMN preferredSpeed REAL")
                db.execSQL(
                    "UPDATE playback_progress SET preferredSpeed = " +
                        "(SELECT audiobooks.preferredSpeed FROM audiobooks WHERE audiobooks.id = playback_progress.bookId)"
                )

                // CONTRACT — rebuild the audiobooks row without the fused
                // columns (rebuilt, not DROP COLUMN, for minSdk 24
                // compatibility — the same pattern as the v14 chapters).
                db.execSQL(
                    "CREATE TABLE audiobooks_new (" +
                        "id TEXT NOT NULL, " +
                        "title TEXT NOT NULL, " +
                        "author TEXT NOT NULL, " +
                        "narrator TEXT NOT NULL, " +
                        "description TEXT NOT NULL, " +
                        "coverDrawableRes INTEGER NOT NULL, " +
                        "coverImageUrl TEXT, " +
                        "genre TEXT NOT NULL, " +
                        "sourceUrl TEXT NOT NULL, " +
                        "isDownloaded INTEGER NOT NULL, " +
                        "totalDurationSeconds INTEGER NOT NULL, " +
                        "totalChapters INTEGER NOT NULL, " +
                        "rating REAL NOT NULL, " +
                        "sourceTreeUri TEXT, " +
                        "PRIMARY KEY(id))"
                )
                db.execSQL(
                    "INSERT INTO audiobooks_new (id, title, author, narrator, description, coverDrawableRes, " +
                        "coverImageUrl, genre, sourceUrl, isDownloaded, totalDurationSeconds, totalChapters, rating, sourceTreeUri) " +
                        "SELECT id, title, author, narrator, description, coverDrawableRes, coverImageUrl, " +
                        "genre, sourceUrl, isDownloaded, totalDurationSeconds, totalChapters, rating, sourceTreeUri FROM audiobooks"
                )
                db.execSQL("DROP TABLE audiobooks")
                db.execSQL("ALTER TABLE audiobooks_new RENAME TO audiobooks")
            }
        }

        /**
         * v15 -> v16 (ADR-0010 — the Work is bibliographic: mergeKey
         * `title|author`, narrator is an Edition property). The works row
         * loses its narrator column and is re-keyed on the narrator-less key
         * (rows that only differed by narrator MERGE into one Work); the
         * library_entries and work_sources anchors follow. Edition ids gain
         * the narrator as a hash input (`hash(mergeKey|narrator|language)`)
         * so two narrations of the same Work keep distinct listening state
         * (ADR-0001), and every edition-scoped row is remapped. The works and
         * work_sources tables are rebuilt TOGETHER in an FK-safe order (the
         * new work_sources references works_new, so the re-pointed workIds
         * validate against the table that will become `works`). Internal (not
         * private) so the JVM test suite can verify the upgrade path against
         * a real v15 database.
         */
        internal val MIGRATION_15_16 = object : Migration(15, 16) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // ---- Step 1: the narrator-less Work key per mergeable row --
                // The new key is computed from the row's own title/author so
                // it agrees with every future write. Blank-key rows (stable
                // per-source ids) are not mapped and keep their ids.
                val workIdMap = HashMap<String, String>()
                db.query("SELECT id, mergeKey, title, author FROM works ORDER BY addedAt ASC, id ASC").use { cursor ->
                    while (cursor.moveToNext()) {
                        val oldId = cursor.getString(0)
                        val mergeKey = cursor.getString(1) ?: ""
                        if (mergeKey.isBlank()) continue
                        val newId = com.slukhayka.audiobooks.data.merge.MergeKey.keyFor(
                            cursor.getString(2) ?: "", cursor.getString(3) ?: ""
                        )
                        if (newId.isNotBlank()) workIdMap[oldId] = newId
                    }
                }

                // ---- Step 2: works rebuilt without narrator, re-keyed and
                // de-duplicated (the earliest row wins; later duplicates only
                // enrich the survivor's series fields via COALESCE).
                db.execSQL(
                    "CREATE TABLE works_new (" +
                        "id TEXT NOT NULL, " +
                        "mergeKey TEXT NOT NULL, " +
                        "title TEXT NOT NULL, " +
                        "author TEXT NOT NULL, " +
                        "seriesTitle TEXT, " +
                        "seriesUrl TEXT, " +
                        "seriesIndex INTEGER, " +
                        "coverImageUrl TEXT, " +
                        "addedAt INTEGER NOT NULL, " +
                        "PRIMARY KEY(id))"
                )
                db.query(
                    "SELECT id, mergeKey, title, author, seriesTitle, seriesUrl, seriesIndex, coverImageUrl, addedAt " +
                        "FROM works ORDER BY addedAt ASC, id ASC"
                ).use { cursor ->
                    while (cursor.moveToNext()) {
                        val oldId = cursor.getString(0)
                        val newId = workIdMap[oldId] ?: oldId
                        db.execSQL(
                            "INSERT OR IGNORE INTO works_new (id, mergeKey, title, author, seriesTitle, " +
                                "seriesUrl, seriesIndex, coverImageUrl, addedAt) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
                            arrayOf(
                                newId, newId,
                                cursor.getString(2) ?: "", cursor.getString(3) ?: "",
                                cursor.getString(4), cursor.getString(5),
                                cursor.getInt(6).takeIf { !cursor.isNull(6) },
                                cursor.getString(7), cursor.getLong(8)
                            )
                        )
                        if (newId != oldId) {
                            db.execSQL(
                                "UPDATE works_new SET seriesTitle = COALESCE(seriesTitle, ?), " +
                                    "seriesUrl = COALESCE(seriesUrl, ?), seriesIndex = COALESCE(seriesIndex, ?) " +
                                    "WHERE id = ?",
                                arrayOf(
                                    cursor.getString(4), cursor.getString(5),
                                    cursor.getInt(6).takeIf { !cursor.isNull(6) },
                                    newId
                                )
                            )
                        }
                    }
                }

                // ---- Step 3: work_sources rebuilt with the re-keyed workIds,
                // its FK pointing at works_new so the new ids validate against
                // the table that will become `works`.
                db.execSQL(
                    "CREATE TABLE work_sources_new (" +
                        "id TEXT NOT NULL, " +
                        "workId TEXT NOT NULL, " +
                        "sourceId TEXT NOT NULL, " +
                        "sourceUrl TEXT NOT NULL, " +
                        "streamOnly INTEGER NOT NULL DEFAULT 0, " +
                        "coverImageUrl TEXT, " +
                        "durationSeconds INTEGER, " +
                        "addedAt INTEGER NOT NULL, " +
                        "PRIMARY KEY(id), " +
                        "FOREIGN KEY(workId) REFERENCES works_new(id) ON DELETE CASCADE)"
                )
                db.query(
                    "SELECT id, workId, sourceId, sourceUrl, streamOnly, coverImageUrl, durationSeconds, addedAt " +
                        "FROM work_sources"
                ).use { cursor ->
                    while (cursor.moveToNext()) {
                        val newWorkId = workIdMap[cursor.getString(1)] ?: cursor.getString(1)
                        db.execSQL(
                            "INSERT INTO work_sources_new (id, workId, sourceId, sourceUrl, streamOnly, " +
                                "coverImageUrl, durationSeconds, addedAt) VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                            arrayOf(
                                cursor.getString(0), newWorkId, cursor.getString(2), cursor.getString(3),
                                cursor.getInt(4), cursor.getString(5),
                                cursor.getLong(6).let { if (cursor.isNull(6)) null else it },
                                cursor.getLong(7)
                            )
                        )
                    }
                }

                // ---- Step 4: library_entries re-pointed to the new Work ids
                // (no FK — safe in place, any time).
                for ((oldId, newId) in workIdMap) {
                    db.execSQL("UPDATE library_entries SET workId = ? WHERE workId = ?", arrayOf(newId, oldId))
                }

                // ---- Step 5: the swap. The old child goes first (dropping
                // `works` would otherwise fire ON DELETE CASCADE into it);
                // renaming works_new to `works` rewrites work_sources_new's
                // FK to reference `works`, matching the Room schema.
                db.execSQL("DROP TABLE work_sources")
                db.execSQL("DROP TABLE works")
                db.execSQL("ALTER TABLE works_new RENAME TO works")
                db.execSQL("ALTER TABLE work_sources_new RENAME TO work_sources")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_works_mergeKey ON works(mergeKey)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_work_sources_workId ON work_sources(workId)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_work_sources_sourceId ON work_sources(sourceId)")

                // ---- Step 6: Edition ids gain the narrator. The Work key of
                // each book is its (re-keyed) works.id via library_entries; a
                // blank-key book falls back to its own id.
                val editionRows = mutableListOf<Array<Any?>>()
                db.query("SELECT id, workId, language, narrator FROM editions").use { cursor ->
                    while (cursor.moveToNext()) {
                        editionRows.add(arrayOf(cursor.getString(0), cursor.getString(1), cursor.getString(2) ?: "", cursor.getString(3) ?: ""))
                    }
                }
                val editionIdMap = HashMap<String, String>()
                for (row in editionRows) {
                    val oldId = row[0] as String
                    val bookId = row[1] as String
                    val language = row[2] as String
                    val narrator = row[3] as String
                    val workKey = db.query(
                        "SELECT w.id FROM works w JOIN library_entries le ON le.workId = w.id " +
                            "WHERE le.id = ? LIMIT 1",
                        arrayOf(bookId)
                    ).use { c -> if (c.moveToFirst()) c.getString(0) ?: "" else "" }
                    editionIdMap[oldId] = com.slukhayka.audiobooks.data.EditionId.forBook(workKey, bookId, narrator, language)
                }
                db.execSQL(
                    "CREATE TABLE editions_new (" +
                        "id TEXT NOT NULL, " +
                        "workId TEXT NOT NULL, " +
                        "language TEXT NOT NULL DEFAULT '', " +
                        "narrator TEXT NOT NULL DEFAULT '', " +
                        "totalChapters INTEGER NOT NULL DEFAULT 0, " +
                        "totalDurationSeconds INTEGER NOT NULL DEFAULT 0, " +
                        "PRIMARY KEY(id))"
                )
                db.query(
                    "SELECT id, workId, language, narrator, totalChapters, totalDurationSeconds FROM editions"
                ).use { cursor ->
                    while (cursor.moveToNext()) {
                        db.execSQL(
                            "INSERT INTO editions_new (id, workId, language, narrator, totalChapters, " +
                                "totalDurationSeconds) VALUES (?, ?, ?, ?, ?, ?)",
                            arrayOf(
                                editionIdMap[cursor.getString(0)] ?: cursor.getString(0),
                                cursor.getString(1), cursor.getString(2) ?: "", cursor.getString(3) ?: "",
                                cursor.getInt(4), cursor.getLong(5)
                            )
                        )
                    }
                }
                db.execSQL("DROP TABLE editions")
                db.execSQL("ALTER TABLE editions_new RENAME TO editions")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_editions_workId ON editions(workId)")

                // ---- Step 7: edition-scoped children remapped to the new
                // ids. chapters/sources/bookmarks update in place; the
                // playback_progress PRIMARY KEY is the editionId, so it is
                // rebuilt.
                for ((oldId, newId) in editionIdMap) {
                    if (oldId == newId) continue
                    db.execSQL("UPDATE chapters SET editionId = ? WHERE editionId = ?", arrayOf(newId, oldId))
                    db.execSQL("UPDATE sources SET editionId = ? WHERE editionId = ?", arrayOf(newId, oldId))
                    db.execSQL("UPDATE bookmarks SET editionId = ? WHERE editionId = ?", arrayOf(newId, oldId))
                }
                db.execSQL(
                    "CREATE TABLE playback_progress_new (" +
                        "editionId TEXT NOT NULL, " +
                        "bookId TEXT NOT NULL, " +
                        "currentChapterIndex INTEGER NOT NULL, " +
                        "currentPositionSeconds INTEGER NOT NULL, " +
                        "lastListenedAt INTEGER NOT NULL, " +
                        "isCompleted INTEGER NOT NULL, " +
                        "lastPausedAtEpochMs INTEGER, " +
                        "preferredSpeed REAL, " +
                        "PRIMARY KEY(editionId))"
                )
                db.query(
                    "SELECT editionId, bookId, currentChapterIndex, currentPositionSeconds, lastListenedAt, " +
                        "isCompleted, lastPausedAtEpochMs, preferredSpeed FROM playback_progress"
                ).use { cursor ->
                    while (cursor.moveToNext()) {
                        db.execSQL(
                            "INSERT INTO playback_progress_new (editionId, bookId, currentChapterIndex, " +
                                "currentPositionSeconds, lastListenedAt, isCompleted, lastPausedAtEpochMs, " +
                                "preferredSpeed) VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                            arrayOf(
                                editionIdMap[cursor.getString(0)] ?: cursor.getString(0),
                                cursor.getString(1), cursor.getInt(2), cursor.getLong(3), cursor.getLong(4),
                                cursor.getInt(5),
                                if (cursor.isNull(6)) null else cursor.getLong(6),
                                if (cursor.isNull(7)) null else cursor.getFloat(7)
                            )
                        )
                    }
                }
                db.execSQL("DROP TABLE playback_progress")
                db.execSQL("ALTER TABLE playback_progress_new RENAME TO playback_progress")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_playback_progress_bookId ON playback_progress(bookId)")
            }
        }

        /**
         * Spec-25 (#171): v16 -> v17 adds the universe cache — the `universes`
         * table plus the two nullable anchor columns on the (so far empty)
         * `series` table (the universe the series belongs to and its order
         * inside it). Pure additions: no existing row is touched, so the
         * migration is trivially safe on any v16 database. Internal (not
         * private) so the JVM test suite can verify the upgrade path against
         * a real v16 database.
         */
        internal val MIGRATION_16_17 = object : Migration(16, 17) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS universes (" +
                        "id TEXT NOT NULL, " +
                        "name TEXT NOT NULL, " +
                        "PRIMARY KEY(id))"
                )
                db.execSQL("ALTER TABLE series ADD COLUMN universeId TEXT")
                db.execSQL("ALTER TABLE series ADD COLUMN positionInUniverse INTEGER")
            }
        }

        /**
         * Spec-25: v17 -> v18 gives the series-universe cache a bounded TTL —
         * `series_members.resolvedAt` (epoch millis) marks when a book's
         * resolution happened, so the Wikidata fallback can re-resolve stale
         * rows instead of persisting forever. Pure addition: pre-existing
         * memberships get a NULL timestamp, which the resolver treats as
         * stale (one refresh on the next book open). Internal (not private)
         * so the JVM test suite can verify the upgrade path against a real
         * v17 database.
         */
        internal val MIGRATION_17_18 = object : Migration(17, 18) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE series_members ADD COLUMN resolvedAt INTEGER")
            }
        }

        /**
         * v18 -> v19 (spec-26 T7): the series' last publication year (P577) —
         * the age signal of the tiered refresh rule. Pure addition: pre-
         * existing series rows get a NULL year, which the tier treats as
         * unknown-age (never hot; warm only when the series sits at the chain
         * tail). Internal (not private) so the JVM test suite can verify the
         * upgrade path against a real v18 database.
         */
        internal val MIGRATION_18_19 = object : Migration(18, 19) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE series ADD COLUMN publicationYear INTEGER")
            }
        }

        /**
         * Spec-40 #281: v19 -> v20 adds the local reviewer-mute table — one
         * row per author whose reviews THIS listener hides (reversible, local
         * moderation v1). Pure addition: no existing row is touched, so the
         * migration is trivially safe on any v19 database. Internal (not
         * private) so the JVM test suite can verify the upgrade path against
         * a real v19 database.
         */
        internal val MIGRATION_19_20 = object : Migration(19, 20) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS hidden_reviewers (" +
                        "authorName TEXT NOT NULL, " +
                        "hiddenAt INTEGER NOT NULL, " +
                        "PRIMARY KEY(authorName))"
                )
            }
        }

        /** #290: local-only explicit recommendation feedback. */
        internal val MIGRATION_20_21 = object : Migration(20, 21) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS recommendation_preferences (" +
                        "kind TEXT NOT NULL, " +
                        "targetKey TEXT NOT NULL, " +
                        "sourceWorkId TEXT NOT NULL, " +
                        "createdAt INTEGER NOT NULL, " +
                        "PRIMARY KEY(kind, targetKey))"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS index_recommendation_preferences_sourceWorkId " +
                        "ON recommendation_preferences(sourceWorkId)"
                )
            }
        }

        /**
         * Spec-42 #304 expand gate. All structures are additive; the
         * provenance-bearing assertion stays separate from its normalized,
         * indexed Work↔genre projection.
         */
        internal val MIGRATION_21_22 = object : Migration(21, 22) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS work_facets (workId TEXT NOT NULL, canonicalAuthorId TEXT, updatedAt INTEGER NOT NULL, PRIMARY KEY(workId))")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_work_facets_canonicalAuthorId ON work_facets(canonicalAuthorId)")
                db.execSQL("CREATE TABLE IF NOT EXISTS work_facet_series (workId TEXT NOT NULL, seriesId TEXT NOT NULL, PRIMARY KEY(workId, seriesId))")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_work_facet_series_seriesId ON work_facet_series(seriesId)")
                db.execSQL("CREATE TABLE IF NOT EXISTS genre_facets (id TEXT NOT NULL, displayName TEXT NOT NULL, normalizedName TEXT NOT NULL, PRIMARY KEY(id))")
                db.execSQL("CREATE TABLE IF NOT EXISTS work_genres (workId TEXT NOT NULL, genreId TEXT NOT NULL, sourceId TEXT NOT NULL, PRIMARY KEY(workId, genreId, sourceId))")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_work_genres_genreId ON work_genres(genreId)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_work_genres_workId_sourceId ON work_genres(workId, sourceId)")
                db.execSQL("CREATE TABLE IF NOT EXISTS genre_assertion_states (workId TEXT NOT NULL, sourceId TEXT NOT NULL, documentUpdatedAt INTEGER NOT NULL, PRIMARY KEY(workId, sourceId))")
                db.execSQL("CREATE TABLE IF NOT EXISTS genre_assertions (id TEXT NOT NULL, assertionId TEXT NOT NULL, workId TEXT NOT NULL, genreId TEXT NOT NULL, rawText TEXT NOT NULL, sourceId TEXT NOT NULL, observedAt INTEGER NOT NULL, PRIMARY KEY(id))")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_genre_assertions_workId ON genre_assertions(workId)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_genre_assertions_genreId ON genre_assertions(genreId)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_genre_assertions_sourceId ON genre_assertions(sourceId)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_genre_assertions_assertionId ON genre_assertions(assertionId)")
                db.execSQL("CREATE TABLE IF NOT EXISTS edition_facets (editionId TEXT NOT NULL, workId TEXT NOT NULL, narratorId TEXT, language TEXT, durationSeconds INTEGER, durationBucketId TEXT, chapterCount INTEGER, isAbridged INTEGER, availabilityAvailable INTEGER, availabilityObservedAtMillis INTEGER, availabilityTtlSeconds INTEGER, updatedAt INTEGER NOT NULL, PRIMARY KEY(editionId))")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_edition_facets_workId ON edition_facets(workId)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_edition_facets_narratorId ON edition_facets(narratorId)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_edition_facets_durationBucketId ON edition_facets(durationBucketId)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_edition_facets_language ON edition_facets(language)")
                db.execSQL("CREATE TABLE IF NOT EXISTS author_facets (id TEXT NOT NULL, displayName TEXT NOT NULL, normalizedName TEXT NOT NULL, updatedAt INTEGER NOT NULL, PRIMARY KEY(id))")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_author_facets_normalizedName ON author_facets(normalizedName)")
                db.execSQL("CREATE TABLE IF NOT EXISTS author_aliases (authorId TEXT NOT NULL, normalizedAlias TEXT NOT NULL, rawAlias TEXT NOT NULL, sourceId TEXT NOT NULL, observedAt INTEGER NOT NULL, PRIMARY KEY(authorId, normalizedAlias, sourceId))")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_author_aliases_normalizedAlias ON author_aliases(normalizedAlias)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_author_aliases_sourceId ON author_aliases(sourceId)")
                backfillFacetProjections(db)
            }
        }

        /** #392 — downloadState for Library Entry (IDLE default). */
        internal val MIGRATION_22_23 = object : Migration(22, 23) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE library_entries ADD COLUMN downloadState TEXT NOT NULL DEFAULT 'IDLE'")
            }
        }

        /**
         * #399 — person-bookmarks foundation: create the `person_bookmarks`
         * table and add `editions.addedAt` (backfilling existing rows with the
         * current timestamp so every known Edition starts as 'seen'). The new
         * table is additive — no existing row is touched, so the migration is
         * trivially safe on any v23 database.
         */
        internal val MIGRATION_23_24 = object : Migration(23, 24) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // New table: person bookmarks (kind + id composite PK).
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS person_bookmarks (
                        kind TEXT NOT NULL,
                        id TEXT NOT NULL,
                        displayName TEXT NOT NULL,
                        normalizedName TEXT NOT NULL,
                        createdAt INTEGER NOT NULL,
                        lastSeenAt INTEGER NOT NULL DEFAULT 0,
                        lastNotifiedAt INTEGER NOT NULL DEFAULT 0,
                        notifyEnabled INTEGER NOT NULL DEFAULT 1,
                        updatedAt INTEGER NOT NULL,
                        PRIMARY KEY(kind, id)
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS index_person_bookmarks_normalizedName ON person_bookmarks(normalizedName)")
                // Add editions.addedAt (backfill existing rows with now).
                db.execSQL("ALTER TABLE editions ADD COLUMN addedAt INTEGER NOT NULL DEFAULT 0")
                db.execSQL("UPDATE editions SET addedAt = (strftime('%s','now') * 1000) WHERE addedAt = 0")
            }
        }

        /** Add notification state without replacing the shipped v25/v26 migrations. */
        internal val MIGRATION_26_27 = object : Migration(26, 27) {
            override fun migrate(db: SupportSQLiteDatabase) {
                val hasCount = db.query("PRAGMA table_info(person_bookmarks)").use { cursor ->
                    var found = false
                    while (cursor.moveToNext()) {
                        if (cursor.getString(cursor.getColumnIndexOrThrow("name")) == "lastNotifiedCount") found = true
                    }
                    found
                }
                if (!hasCount) db.execSQL("ALTER TABLE person_bookmarks ADD COLUMN lastNotifiedCount INTEGER NOT NULL DEFAULT 0")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_works_addedAt_id ON works(addedAt DESC, id ASC)")
            }
        }

        /** Public for the migration acceptance test; replay is idempotent. */
        internal fun backfillFacetProjections(db: SupportSQLiteDatabase) {
            db.execSQL(
                "INSERT OR IGNORE INTO edition_facets (editionId, workId, narratorId, language, durationSeconds, durationBucketId, chapterCount, isAbridged, availabilityAvailable, availabilityObservedAtMillis, availabilityTtlSeconds, updatedAt) " +
                    "SELECT e.id, COALESCE(le.workId, e.workId), NULL, NULLIF(e.language, ''), " +
                    "CASE WHEN e.totalDurationSeconds > 0 AND e.totalDurationSeconds != ? AND e.totalDurationSeconds <= ? THEN e.totalDurationSeconds ELSE NULL END, " +
                    "NULL, CASE WHEN e.totalChapters > 0 THEN e.totalChapters ELSE NULL END, NULL, NULL, NULL, NULL, 0 " +
                    "FROM editions e LEFT JOIN library_entries le ON le.id=e.workId",
                arrayOf(DurationBuckets.FABRICATED_LEGACY_SECONDS, DurationSanity.MAX_PLAUSIBLE_SECONDS)
            )
            EditionDurationPolicy.buckets.forEach { bucket ->
                val secondsRange = EditionDurationPolicy.secondsRangeFor(bucket)
                db.execSQL(
                    "UPDATE edition_facets SET durationBucketId=? " +
                        "WHERE durationBucketId IS NULL AND durationSeconds BETWEEN ? AND ? AND durationSeconds != ?",
                    arrayOf<Any>(
                        bucket.wireName,
                        secondsRange.first,
                        secondsRange.last,
                        DurationBuckets.FABRICATED_LEGACY_SECONDS
                    )
                )
            }
            db.query("SELECT id, author FROM works").use { cursor ->
                while (cursor.moveToNext()) {
                    val workId = cursor.getString(0)
                    val author = cursor.getString(1)
                    val normalizedAuthor = FacetIdentity.normalizedText(author)
                    val authorId = normalizedAuthor?.let { FacetIdentity.boundedId("author", it) }
                    if (authorId != null) {
                        db.execSQL(
                            "INSERT OR IGNORE INTO author_facets (id, displayName, normalizedName, updatedAt) VALUES (?, ?, ?, 0)",
                            arrayOf(authorId, author.trim().take(120), normalizedAuthor.take(120))
                        )
                        db.execSQL(
                            "INSERT OR IGNORE INTO author_aliases (authorId, normalizedAlias, rawAlias, sourceId, observedAt) VALUES (?, ?, ?, 'legacy:works', 0)",
                            arrayOf(authorId, normalizedAuthor.take(120), author.take(120))
                        )
                    }
                    db.execSQL(
                        "INSERT OR IGNORE INTO work_facets (workId, canonicalAuthorId, updatedAt) VALUES (?, ?, 0)",
                        arrayOf(workId, authorId)
                    )
                }
            }
            db.execSQL("INSERT OR IGNORE INTO work_facet_series (workId, seriesId) SELECT workId, seriesId FROM series_members")
            db.query(
                "SELECT le.workId, a.id, a.genre FROM audiobooks a " +
                    "JOIN library_entries le ON le.id=a.id WHERE TRIM(a.genre) != ''"
            ).use { cursor ->
                while (cursor.moveToNext()) {
                    val workId = cursor.getString(0)
                    val bookId = cursor.getString(1)
                    val rawText = cursor.getString(2)
                    GenreIdentity.fromSourceText(rawText).forEach { genre ->
                        db.execSQL(
                            "INSERT OR IGNORE INTO genre_facets (id, displayName, normalizedName) VALUES (?, ?, ?)",
                            arrayOf(genre.id, genre.label, FacetIdentity.normalizedText(genre.label).orEmpty())
                        )
                        db.execSQL(
                            "INSERT OR IGNORE INTO work_genres (workId, genreId, sourceId) VALUES (?, ?, 'legacy:audiobooks')",
                            arrayOf(workId, genre.id)
                        )
                        db.execSQL(
                            "INSERT OR IGNORE INTO genre_assertions (id, assertionId, workId, genreId, rawText, sourceId, observedAt) VALUES (?, ?, ?, ?, ?, 'legacy:audiobooks', 0)",
                            arrayOf("legacy:$bookId:${genre.id}", "legacy:$bookId", workId, genre.id, rawText)
                        )
                    }
                    db.execSQL(
                        "INSERT OR IGNORE INTO genre_assertion_states (workId, sourceId, documentUpdatedAt) VALUES (?, 'legacy:audiobooks', 0)",
                        arrayOf(workId)
                    )
                    db.execSQL(
                        "UPDATE genre_assertion_states SET documentUpdatedAt=0 " +
                            "WHERE workId=? AND sourceId='legacy:audiobooks' AND documentUpdatedAt<0",
                        arrayOf(workId)
                    )
                }
            }
        }

        /** v24 -> v25: feed paging walks `addedAt, id` instead of re-sorting per page. */
        internal val MIGRATION_24_25 = object : Migration(24, 25) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE INDEX IF NOT EXISTS index_works_addedAt_id ON works(addedAt DESC, id ASC)")
            }
        }

        /**
         * Spec #462 Implementation Decision 6 (#467): v25 -> v26 adds the
         * `feed_snapshots` table — the persisted feed snapshot (source id,
         * feed key, page/cursor, fetched-at, JSON cards) the Огляд feeds read
         * before any network call. Pure addition: one new table, no existing
         * row is touched, so the migration is trivially safe on any v25
         * database. Internal (not private) so the JVM test suite can verify
         * the upgrade path against a real v25 database.
         */
        internal val MIGRATION_25_26 = object : Migration(25, 26) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS feed_snapshots (" +
                        "sourceId TEXT NOT NULL, " +
                        "feedKey TEXT NOT NULL, " +
                        "pageCursor TEXT NOT NULL, " +
                        "fetchedAt INTEGER NOT NULL, " +
                        "cardsJson TEXT NOT NULL, " +
                        "PRIMARY KEY(sourceId, feedKey, pageCursor))"
                )
            }
        }

        /** Both historical v27 lanes converge without losing their own data. */
        internal val MIGRATION_27_28 = object : Migration(27, 28) {
            override fun migrate(db: SupportSQLiteDatabase) {
                MIGRATION_26_27.migrate(db)
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS popularity_assertions (" +
                        "id TEXT NOT NULL, " +
                        "kind TEXT NOT NULL, " +
                        "mergeKey TEXT NOT NULL, " +
                        "rawValue TEXT NOT NULL, " +
                        "sourceId TEXT NOT NULL, " +
                        "observedAt INTEGER NOT NULL, " +
                        "PRIMARY KEY(id))"
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS index_popularity_assertions_mergeKey ON popularity_assertions(mergeKey)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_popularity_assertions_sourceId ON popularity_assertions(sourceId)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_popularity_assertions_kind ON popularity_assertions(kind)")
            }
        }

        /**
         * ADR-0040 — the genre document cursor gains its provenance rank.
         * Legacy rows (every pre-29 write is a catalogue/import/shared-sync
         * document) read as enumeration, so rank-aware replacement changes
         * nothing for stored state.
         */
         internal val MIGRATION_28_29 = object : Migration(28, 29) {
             override fun migrate(db: SupportSQLiteDatabase) {
                 db.execSQL(
                     "ALTER TABLE genre_assertion_states ADD COLUMN provenance TEXT NOT NULL DEFAULT 'enumeration'"
                 )
             }
         }

         /** v29 -> v30 (#482): the per-book embedding cache. */
         internal val MIGRATION_31_32 = object : Migration(31, 32) {
             override fun migrate(db: SupportSQLiteDatabase) {
                 // #695 — the fork's frozen attribution. Nullable columns, so
                 // every existing (non-fork) collection stays valid as-is.
                 db.execSQL("ALTER TABLE `listener_collections` ADD COLUMN `sourceDocumentId` TEXT")
                 db.execSQL("ALTER TABLE `listener_collections` ADD COLUMN `sourceTitle` TEXT")
                 db.execSQL("ALTER TABLE `listener_collections` ADD COLUMN `sourcePseudonym` TEXT")
                 db.execSQL("ALTER TABLE `listener_collections` ADD COLUMN `snapshotAt` INTEGER")
             }
         }

         /**
          * #812 — v39 -> v40: решта слідів 4read, які я пропустив.
          *
          * Суцільний пошук по ВСІХ таблицях показав сліди в семи, а не в
          * двох: `library_entries` (50), `works` (48), `editions` і
          * `edition_facets` (5+5), `author_aliases` (73).
          *
          * Тут важливо розрізняти: рядки, що НАЛЕЖАТЬ 4read, видаляємо;
          * а плейсхолдер `"4read Voice Narrator"` (ADR-0004) означає лише
          * «начитка невідома» — тож у справжніх видань Lihtar чи SoundBooks
          * очищаємо поле начитки, а не саме видання. Видалення знищило б
          * робочі книжки інших джерел.
          */
         internal val MIGRATION_39_40 = object : Migration(39, 40) {
             override fun migrate(db: SupportSQLiteDatabase) {
                 // Записи бібліотеки, що належали 4read.
                 db.execSQL("DELETE FROM `library_entries` WHERE `id` LIKE '4read-%'")
                 // Ідентичність 4read у полях роботи — очищаємо, не видаляємо:
                 // Work спільний, і його може тримати видання іншого джерела.
                 db.execSQL("UPDATE `works` SET `seriesUrl` = NULL WHERE `seriesUrl` LIKE '%4read%' OR `seriesUrl` LIKE '%reasd%'")
                 db.execSQL("UPDATE `works` SET `coverImageUrl` = NULL WHERE `coverImageUrl` LIKE '%4read%' OR `coverImageUrl` LIKE '%reasd%'")
                 // Плейсхолдер начитки — це «невідомо», а не назва.
                 db.execSQL("UPDATE `editions` SET `narrator` = '' WHERE `narrator` LIKE '%4read%' OR `narrator` LIKE '%reasd%'")
                 db.execSQL("UPDATE `edition_facets` SET `narratorId` = NULL WHERE `narratorId` LIKE '%4read%' OR `narratorId` LIKE '%reasd%'")
                 // Псевдоніми, що прийшли від 4read.
                 db.execSQL("DELETE FROM `author_aliases` WHERE `sourceId` LIKE '%4read%' OR `sourceId` LIKE '%reasd%'")
                 // І те, що вже чистилось раніше — щоб прохід був один.
                 db.execSQL("DELETE FROM `audiobooks` WHERE `sourceUrl` LIKE '%4read.org%' OR `sourceUrl` LIKE '%reasd.org%'")
                 db.execSQL("DELETE FROM `work_sources` WHERE `sourceUrl` LIKE '%4read.org%' OR `sourceUrl` LIKE '%reasd.org%'")
                 db.execSQL("DELETE FROM `feed_snapshots` WHERE `sourceId` LIKE '%4read%' OR `sourceId` LIKE '%reasd%'")
             }
         }

         /**
          * #812 — v40 -> v41: `source_tracks` — таблиця, яку я пропустив.
          *
          * Обхід УСІХ треків показав адресу 4read, що досі лежала в базі:
          * `https://reasd.org/4769/…`. Вісім попередніх чисток її не чіпали,
          * бо жодна не згадувала `source_tracks`. Мета — щоб того аудіо не
          * було НІДЕ, тож адреса мусить зникнути, навіть якщо зараз вона
          * віддає 403.
          */
         /**
          * #812 — v41 -> v42: начитка `audiobooks` — те, що лишилось.
          *
          * Обхід показав: `source_tracks` очищено, але 19 рядків `audiobooks`
          * досі несуть `"4read Voice Narrator"`. Я чистив це значення лише в
          * `editions` і `edition_facets`, а таблицю книжок — ні. За ADR-0004
          * це плейсхолдер «начитка невідома», тож очищаємо поле, а не
          * видаляємо книжку.
          */
         /**
          * #812 — v42 -> v43: жанр `"4read Каталог"` — останній видимий слід.
          *
          * Обхід по колонках показав: напис сидів не в начитці, а в жанрі —
          * 19 книжок мали `genre = "4read Каталог"`, і це видно в бібліотеці.
          * Прибираємо значення, а не книжки: жанр — це мітка, а не сутність.
          */
         /**
          * UI: назви розділів, збережені в URL-кодуванні.
          *
          * Джерело віддає імена файлів як `%D0%94%D1%96%D0%BD...`, і раніше
          * вони лягали в базу без декодування — у міні-плеєрі й списку
          * розділів було видно «%D0%9D…». Парсер виправлено; цей прохід
          * лікує те, що вже збережено.
          *
          * Версію 44 випущено в 1.4.1, тому вона лишається рівно такою:
          * перевизначати випущену схему не можна (див. [MIGRATION_44_45]).
          */
         internal val MIGRATION_43_44 = object : Migration(43, 44) {
             override fun migrate(db: SupportSQLiteDatabase) {
                 val updates = mutableListOf<Pair<String, String>>()
                 db.query("SELECT id, title FROM chapters WHERE title LIKE '%D0%' OR title LIKE '%D1%'").use { cur ->
                     while (cur.moveToNext()) {
                         val id = cur.getString(0) ?: continue
                         val title = cur.getString(1) ?: continue
                         val decoded = runCatching {
                             java.net.URLDecoder.decode(title, "UTF-8")
                         }.getOrDefault(title)
                         if (decoded != title) updates += id to decoded
                     }
                 }
                 updates.forEach { (id, title) ->
                     db.execSQL("UPDATE `chapters` SET `title` = ? WHERE `id` = ?", arrayOf(title, id))
                 }
             }
         }

         /**
          * Spec-53 T3 (#710) — v44 -> v45: the persistent listener-submission
          * states. The pasted link's local copy keeps `AWAITING_PLAY` until the
          * player's real playing event settles it, so a restart loses nothing.
          *
          * Нова версія, а не 44: версію 44 вже випущено в 1.4.1 (ремонт назв),
          * і перевизначати випущену схему не можна — інакше Room падає на
          * «changed schema but forgot to update the version number» у кожного,
          * хто оновлюється з 1.4.1.
          */
         internal val MIGRATION_44_45 = object : Migration(44, 45) {
             override fun migrate(db: SupportSQLiteDatabase) {
                 db.execSQL(
                     "CREATE TABLE IF NOT EXISTS `submission_states` (" +
                         "`sourceId` TEXT NOT NULL, " +
                         "`url` TEXT NOT NULL, " +
                         "`bookId` TEXT NOT NULL, " +
                         "`metadataJson` TEXT NOT NULL, " +
                         "`channelId` TEXT NOT NULL, " +
                         "`state` TEXT NOT NULL, " +
                         "`reason` TEXT, " +
                         "`createdAt` INTEGER NOT NULL, " +
                         "`updatedAt` INTEGER NOT NULL, " +
                         "PRIMARY KEY(`sourceId`))"
                 )
             }
         }

         /**
          * ADR-0046 / spec-54 T13 (#863) — v45 -> v46: the `readthroughs` table.
          *
          * This step is ADDITIVE and conservative: it creates the table and
          * touches no existing row, so nothing is lost and nothing is guessed.
          * Backfilling the existing audio rows into audio Readthroughs is the
          * NEXT step, and it may only classify what the data proves.
          */
         internal val MIGRATION_45_46 = object : Migration(45, 46) {
             override fun migrate(db: SupportSQLiteDatabase) {
                 db.execSQL(
                     "CREATE TABLE IF NOT EXISTS `readthroughs` (" +
                         "`id` TEXT NOT NULL, " +
                         "`libraryEntryId` TEXT NOT NULL, " +
                         "`workId` TEXT NOT NULL, " +
                         "`format` TEXT NOT NULL, " +
                         "`state` TEXT NOT NULL, " +
                         "`startedAt` INTEGER NOT NULL, " +
                         "`finishedAt` INTEGER, " +
                         "`editionId` TEXT, " +
                         "`unit` TEXT NOT NULL, " +
                         "`unitValue` INTEGER NOT NULL, " +
                         "`journalJson` TEXT NOT NULL DEFAULT '[]', " +
                         "PRIMARY KEY(`id`))"
                 )
                 db.execSQL("CREATE INDEX IF NOT EXISTS index_readthroughs_libraryEntryId ON `readthroughs`(`libraryEntryId`)")
                 db.execSQL("CREATE INDEX IF NOT EXISTS index_readthroughs_workId ON `readthroughs`(`workId`)")

                 // ADR-0046 §7 — the CONSERVATIVE backfill: every existing
                 // library row becomes an AUDIO Readthrough of its Work, and
                 // nothing is deleted, hidden or guessed. The state comes from
                 // evidence only: a completed playback row PROVES "finished",
                 // a progress row proves "in progress", and its position is the
                 // observed seconds. No row at all means PLANNED with zero —
                 // never an invented progress (ADR-0014).
                 //
                 // The id is deterministic (`rt-audio-<entryId>`), so running
                 // the migration twice cannot duplicate a pass, and the journal
                 // starts empty: the old data never journaled, and inventing
                 // records for it would be a lie.
                 db.execSQL(
                     "INSERT OR IGNORE INTO `readthroughs` (" +
                         "`id`, `libraryEntryId`, `workId`, `format`, `state`, `startedAt`, " +
                         "`finishedAt`, `editionId`, `unit`, `unitValue`, `journalJson`) " +
                         "SELECT " +
                         "'rt-audio-' || e.`id`, e.`id`, e.`workId`, 'AUDIO', " +
                         "CASE " +
                         "WHEN p.`isCompleted` = 1 THEN 'FINISHED' " +
                         "WHEN p.`editionId` IS NOT NULL THEN 'IN_PROGRESS' " +
                         "ELSE 'PLANNED' END, " +
                         "e.`createdAt`, " +
                         "CASE WHEN p.`isCompleted` = 1 THEN p.`lastListenedAt` ELSE NULL END, " +
                         "ed.id, 'SECONDS', " +
                         // ADR-0046 §3 — the live position stays in Listening
                         // State: the pass stores NO second copy of it, so its
                         // unit value starts at zero and the player remains the
                         // one truth about where the listener is.
                         "0, '[]' " +
                         AUDIO_EVIDENCE
                 )
             }
         }

         /**
          * ADR-0047 / spec-54 T09 (#867) — v46 -> v47: `library_entries.origin`.
          *
          * Every EXISTING row gets UNKNOWN: the fact was never recorded, and
          * nothing in the data proves how those links began. Marking them
          * AUTO_SEED would be exactly the guesswork the ADR forbids. UNKNOWN
          * rows are visible in «Імпортоване» with two explicit actions, so
          * nothing disappears and nothing is hidden without explanation.
          */
         internal val MIGRATION_46_47 = object : Migration(46, 47) {
             override fun migrate(db: SupportSQLiteDatabase) {
                 db.execSQL(
                     "ALTER TABLE `library_entries` ADD COLUMN `origin` TEXT NOT NULL DEFAULT 'UNKNOWN'"
                 )
             }
         }

/**
          * #823 — v47 -> v48 (перенумеровано: 45 зайнята readthroughs): the local search index. An FTS4 projection of
          * the Catalog Mirror (one folded row per mergeable Work) that
          * answers listener search with zero network requests. The fold
          * needs Kotlin, so the migration creates the table and backfills
          * it through [backfillWorkSearchIndex] instead of SQL INSERTs.
          *
          * FTS4, not FTS5: FTS5/unicode61 is unavailable in Robolectric's
          * bundled SQLite, while FTS4 runs on real Android and under test.
          */
         internal val MIGRATION_47_48 = object : Migration(47, 48) {
             override fun migrate(db: SupportSQLiteDatabase) {
                 db.execSQL(
                     "CREATE VIRTUAL TABLE IF NOT EXISTS `works_fts` USING FTS4(" +
                         "`workId` TEXT NOT NULL, " +
                         "`title` TEXT NOT NULL, " +
                         "`author` TEXT NOT NULL, " +
                         "`series` TEXT NOT NULL, " +
                         "`narrator` TEXT NOT NULL)"
                 )
                 backfillWorkSearchIndex(db)
             }
         }

/**
          * #916 — v48 -> v49: the local facts of the social layer,
          * `docs/specs/2026-09-16-social-layer.md` §5. Additive only — two new
          * tables, no existing table is touched, so every v48 row (library,
          * progress, collections, readthroughs, the search index) survives
          * untouched.
          *
          * `friendship_states` holds the listener's own side of a friendship as
          * the state of the request, keyed by the peer's PSEUDONYM (never a
          * uid); `social_blocks` holds one row per block DIRECTION — the action
          * is one-sided, and only the pair makes the consequence two-sided.
          * Both start EMPTY, which is the truth for a fresh install and for an
          * upgrade: no friendship or block was recorded before this version,
          * and none is invented (§6.4).
          *
          * Internal (not private) so the JVM test suite can verify the upgrade
          * path against a real v48 database.
          */
         internal val MIGRATION_48_49 = object : Migration(48, 49) {
             override fun migrate(db: SupportSQLiteDatabase) {
                 db.execSQL(
                     "CREATE TABLE IF NOT EXISTS `friendship_states` (" +
                         "`pseudonym` TEXT NOT NULL, " +
                         "`state` TEXT NOT NULL, " +
                         "`updatedAt` INTEGER NOT NULL, " +
                         "PRIMARY KEY(`pseudonym`))"
                 )
                 db.execSQL(
                     "CREATE TABLE IF NOT EXISTS `social_blocks` (" +
                         "`pseudonym` TEXT NOT NULL, " +
                         "`direction` TEXT NOT NULL, " +
                         "`blockedAt` INTEGER NOT NULL, " +
                         "PRIMARY KEY(`pseudonym`, `direction`))"
                 )
             }
         }

         /**
          * #1101 — the repair half of the 4read purge.
          *
          * Nine migrations between v32 and v42 ran
          * `DELETE FROM audiobooks WHERE sourceUrl LIKE '%4read.org%' OR
          * sourceUrl LIKE '%reasd.org%'` and cleaned `sources`,
          * `source_tracks`, `work_sources` and `feed_snapshots` alongside —
          * but never `bookmarks`, `playback_progress` or `playback_events`,
          * and none of those three carries a foreign key. Every bookmark the
          * purge orphaned is therefore still on the device, showing as a
          * «Збережене» row labelled «Аудіокнига» whose tap silently does
          * nothing (#1081, reproduced on the device).
          *
          * A `LIKE` on the source URL would repeat the purge's own guess about
          * which books were fake. The subquery is the honest predicate — a
          * row is removed when, and only when, its `bookId` resolves to no
          * book — so a real bookmark can never be caught by it, whatever the
          * book's URL says. Exactly three deletes, exactly one column each;
          * books, Works, Sources and Library Entries are untouched.
          *
          * The same predicate also runs at every start
          * ([com.slukhayka.audiobooks.data.listening.OrphanListeningStatePurge]):
          * this migration heals the installs that already crossed v32→v42,
          * the startup pass keeps healing whatever else leaves a dependant
          * behind.
          */
         internal val MIGRATION_49_50 = object : Migration(49, 50) {
             override fun migrate(db: SupportSQLiteDatabase) {
                 db.execSQL(
                     "DELETE FROM `bookmarks` WHERE `bookId` NOT IN (SELECT `id` FROM `audiobooks`)"
                 )
                 db.execSQL(
                     "DELETE FROM `playback_progress` WHERE `bookId` NOT IN (SELECT `id` FROM `audiobooks`)"
                 )
                 db.execSQL(
                     "DELETE FROM `playback_events` WHERE `bookId` NOT IN (SELECT `id` FROM `audiobooks`)"
                 )
             }
         }

/** Public for the migration acceptance test; replay is idempotent. */
         internal fun backfillWorkSearchIndex(db: SupportSQLiteDatabase): Int {
             var indexed = 0
             db.query("SELECT id, title, author, seriesTitle FROM works WHERE mergeKey != ''").use { cursor ->
                 val idIndex = cursor.getColumnIndexOrThrow("id")
                 val titleIndex = cursor.getColumnIndexOrThrow("title")
                 val authorIndex = cursor.getColumnIndexOrThrow("author")
                 val seriesIndex = cursor.getColumnIndexOrThrow("seriesTitle")
                 while (cursor.moveToNext()) {
                     val workId = cursor.getString(idIndex)
                     val narrator = firstWorkNarrator(db, workId).orEmpty()
                     db.execSQL(
                         "DELETE FROM works_fts WHERE workId = ?",
                         arrayOf(workId)
                     )
                     db.execSQL(
                         "INSERT INTO works_fts(workId, title, author, series, narrator) VALUES (?, ?, ?, ?, ?)",
                         arrayOf(
                             workId,
                             SearchIndexNormalize.titleField(cursor.getString(titleIndex)),
                             SearchIndexNormalize.personField(cursor.getString(authorIndex)),
                             SearchIndexNormalize.titleField(cursor.getString(seriesIndex)),
                             SearchIndexNormalize.personField(narrator)
                         )
                     )
                     indexed++
                 }
             }
             return indexed
         }

private fun firstWorkNarrator(db: SupportSQLiteDatabase, workId: String): String? {
             db.query(
                 "SELECT narrator FROM editions WHERE workId = ? AND narrator != '' LIMIT 1",
                 arrayOf(workId)
             ).use { cursor ->
                 if (cursor.moveToFirst()) return cursor.getString(0)
             }
             db.query(
                 "SELECT narratorId FROM edition_facets WHERE workId = ? AND narratorId IS NOT NULL AND narratorId != '' LIMIT 1",
                 arrayOf(workId)
             ).use { cursor ->
                 if (cursor.moveToFirst()) return cursor.getString(0)
             }
             return null
         }

         internal val MIGRATION_42_43 = object : Migration(42, 43) {
             override fun migrate(db: SupportSQLiteDatabase) {
                 db.execSQL("UPDATE `audiobooks` SET `genre` = '' WHERE `genre` LIKE '%4read%' OR `genre` LIKE '%reasd%'")
                 db.execSQL("UPDATE `audiobooks` SET `narrator` = '' WHERE `narrator` LIKE '%4read%' OR `narrator` LIKE '%reasd%'")
             }
         }

         internal val MIGRATION_41_42 = object : Migration(41, 42) {
             override fun migrate(db: SupportSQLiteDatabase) {
                 db.execSQL("UPDATE `audiobooks` SET `narrator` = '' WHERE `narrator` LIKE '%4read%' OR `narrator` LIKE '%reasd%'")
                 db.execSQL("UPDATE `editions` SET `narrator` = '' WHERE `narrator` LIKE '%4read%' OR `narrator` LIKE '%reasd%'")
                 db.execSQL("UPDATE `edition_facets` SET `narratorId` = NULL WHERE `narratorId` LIKE '%4read%' OR `narratorId` LIKE '%reasd%'")
                 db.execSQL("DELETE FROM `source_tracks` WHERE `url` LIKE '%4read%' OR `url` LIKE '%reasd%'")
             }
         }

         internal val MIGRATION_40_41 = object : Migration(40, 41) {
             override fun migrate(db: SupportSQLiteDatabase) {
                 db.execSQL("DELETE FROM `source_tracks` WHERE `url` LIKE '%4read%' OR `url` LIKE '%reasd%'")
                 db.execSQL("DELETE FROM `sources` WHERE `url` LIKE '%4read%' OR `url` LIKE '%reasd%'")
                 // Про всяк випадок — те, що вже чистилось, щоб прохід був один.
                 db.execSQL("DELETE FROM `audiobooks` WHERE `sourceUrl` LIKE '%4read.org%' OR `sourceUrl` LIKE '%reasd.org%'")
                 db.execSQL("DELETE FROM `feed_snapshots` WHERE `sourceId` LIKE '%4read%' OR `sourceId` LIKE '%reasd%'")
             }
         }

         /** #812 — v38 -> v39: чистка вже з фільтром карток за хостом. */
         internal val MIGRATION_38_39 = object : Migration(38, 39) {
             override fun migrate(db: SupportSQLiteDatabase) {
                 db.execSQL("DELETE FROM `feed_snapshots` WHERE `sourceId` LIKE '%4read%' OR `sourceId` LIKE '%reasd%'")
                 db.execSQL("DELETE FROM `audiobooks` WHERE `sourceUrl` LIKE '%4read.org%' OR `sourceUrl` LIKE '%reasd.org%'")
                 db.execSQL("DELETE FROM `work_sources` WHERE `sourceUrl` LIKE '%4read.org%' OR `sourceUrl` LIKE '%reasd.org%'")
             }
         }

         /**
          * #812 — v37 -> v38: домашня стрічка більше не живе під id «4read».
          *
          * Старий рядок — кеш під легасі-якорем; він буде завантажений заново
          * під нейтральним `"homepage"`. Прибираємо лише його: справжні рядки
          * джерела 4read (якщо лишились) чистить той самий прохід.
          */
         internal val MIGRATION_37_38 = object : Migration(37, 38) {
             override fun migrate(db: SupportSQLiteDatabase) {
                 db.execSQL("DELETE FROM `feed_snapshots` WHERE `sourceId` = '4read' AND `feedKey` = 'homepage-sections'")
                 db.execSQL("DELETE FROM `audiobooks` WHERE `sourceUrl` LIKE '%4read.org%' OR `sourceUrl` LIKE '%reasd.org%'")
                 db.execSQL("DELETE FROM `work_sources` WHERE `sourceUrl` LIKE '%4read.org%' OR `sourceUrl` LIKE '%reasd.org%'")
             }
         }

         /** #812 — v36 -> v37: ще одна чистка (діагностичний прохід під авіарежимом). */
         internal val MIGRATION_36_37 = object : Migration(36, 37) {
             override fun migrate(db: SupportSQLiteDatabase) {
                 db.execSQL("DELETE FROM `feed_snapshots` WHERE `sourceId` LIKE '%4read%' OR `sourceId` LIKE '%reasd%'")
                 db.execSQL("DELETE FROM `audiobooks` WHERE `sourceUrl` LIKE '%4read.org%' OR `sourceUrl` LIKE '%reasd.org%'")
                 db.execSQL("DELETE FROM `work_sources` WHERE `sourceUrl` LIKE '%4read.org%' OR `sourceUrl` LIKE '%reasd.org%'")
             }
         }

         /**
          * #812 — v35 -> v36: чистка вже з гвардією на колективних блоках.
          *
          * Причина відтворення знайдена: колективний блок стрічки зі спільної
          * бази писався в `feed_snapshots` без перевірки джерела. Гвардію
          * поставлено в `CollectiveFeedBlockCodec.fromMap`; цей прохід
          * прибирає те, що встигло накопичитись.
          */
         internal val MIGRATION_35_36 = object : Migration(35, 36) {
             override fun migrate(db: SupportSQLiteDatabase) {
                 db.execSQL("DELETE FROM `feed_snapshots` WHERE `sourceId` LIKE '%4read%' OR `sourceId` LIKE '%reasd%'")
                 db.execSQL("DELETE FROM `audiobooks` WHERE `sourceUrl` LIKE '%4read.org%' OR `sourceUrl` LIKE '%reasd.org%'")
                 db.execSQL("DELETE FROM `work_sources` WHERE `sourceUrl` LIKE '%4read.org%' OR `sourceUrl` LIKE '%reasd.org%'")
             }
         }

         /**
          * #812 — v34 -> v35: той самий відбір, уже з гвардією на читанні.
          *
          * На пристроях, які встигли отримати v34 ДО гвардії
          * `FeedSnapshotStore.freshBooks`, знімок встиг повернутися. Цей
          * прохід чистить іще раз — і саме на ньому видно, чи гвардія тримає:
          * якщо після нього рядки не повертаються, причина закрита.
          */
         internal val MIGRATION_34_35 = object : Migration(34, 35) {
             override fun migrate(db: SupportSQLiteDatabase) {
                 db.execSQL("DELETE FROM `feed_snapshots` WHERE `sourceId` LIKE '%4read%' OR `sourceId` LIKE '%reasd%'")
                 db.execSQL("DELETE FROM `audiobooks` WHERE `sourceUrl` LIKE '%4read.org%' OR `sourceUrl` LIKE '%reasd.org%'")
                 db.execSQL("DELETE FROM `work_sources` WHERE `sourceUrl` LIKE '%4read.org%' OR `sourceUrl` LIKE '%reasd.org%'")
             }
         }

         /**
          * #812 — v33 -> v34: прибрати ПРИЧИНУ, а не лише наслідок.
          *
          * У базі лишався знімок стрічки 4read (`feed_snapshots`,
          * sourceId='4read', feedKey='homepage-sections', ~25 КБ cardsJson),
          * зроблений ДО відмови джерела. v32->v33 вичистила книжки, але не
          * його — і застосунок гідратував каталог із нього заново, повертаючи
          * ті самі 48 порожніх рядків. Перевірено на телефоні: після v33
          * схема стала 33, а книжки лишилися; офлайн той самий DELETE
          * прибрав 48 і 47 рядків до нуля, тобто SQL був правильний.
          */
         internal val MIGRATION_33_34 = object : Migration(33, 34) {
             override fun migrate(db: SupportSQLiteDatabase) {
                 db.execSQL(
                     "DELETE FROM `feed_snapshots` WHERE `sourceId` LIKE '%4read%' " +
                         "OR `sourceId` LIKE '%reasd%'"
                 )
                 db.execSQL(
                     "DELETE FROM `audiobooks` WHERE `sourceUrl` LIKE '%4read.org%' " +
                         "OR `sourceUrl` LIKE '%reasd.org%'"
                 )
                 db.execSQL(
                     "DELETE FROM `work_sources` WHERE `sourceUrl` LIKE '%4read.org%' " +
                         "OR `sourceUrl` LIKE '%reasd.org%'"
                 )
             }
         }

         /**
          * #812 — v32 -> v33: прибрати спадок 4read з даних.
          *
          * #741 зняв 4read з UI, але ніщо не прибрало те, що попередні версії
          * вже імпортували: 48 порожніх рядків `audiobooks` (без розділів і
          * треків) і 47 проєкцій `work_sources` з `4read.org` лишалися в
          * кожній бібліотеці, старшій за відмову, і саме вони сортуються
          * ПЕРШИМИ — це й бачив слухач.
          *
          * Прибираємо лише рядки ідентичності. `works` не чіпаємо: Work
          * спільний для джерел, і його може тримати видання іншого джерела.
          */
         internal val MIGRATION_32_33 = object : Migration(32, 33) {
             override fun migrate(db: SupportSQLiteDatabase) {
                 db.execSQL(
                     "DELETE FROM `audiobooks` WHERE `sourceUrl` LIKE '%4read.org%' " +
                         "OR `sourceUrl` LIKE '%reasd.org%'"
                 )
                 db.execSQL(
                     "DELETE FROM `work_sources` WHERE `sourceUrl` LIKE '%4read.org%' " +
                         "OR `sourceUrl` LIKE '%reasd.org%'"
                 )
             }
         }

         internal val MIGRATION_30_31 = object : Migration(30, 31) {
             override fun migrate(db: SupportSQLiteDatabase) {
                 db.execSQL(
                     "CREATE TABLE IF NOT EXISTS `listener_collections` (" +
                         "`id` TEXT NOT NULL, `title` TEXT NOT NULL, " +
                         "`description` TEXT NOT NULL, `createdAt` INTEGER NOT NULL, " +
                         "PRIMARY KEY(`id`))"
                 )
                 db.execSQL(
                     "CREATE TABLE IF NOT EXISTS `listener_collection_items` (" +
                         "`collectionId` TEXT NOT NULL, `bookId` TEXT NOT NULL, " +
                         "`reason` TEXT NOT NULL, `addedAt` INTEGER NOT NULL, " +
                         "PRIMARY KEY(`collectionId`, `bookId`))"
                 )
                 db.execSQL(
                     "CREATE INDEX IF NOT EXISTS `index_listener_collection_items_collectionId` " +
                         "ON `listener_collection_items` (`collectionId`)"
                 )
                 db.execSQL(
                     "CREATE INDEX IF NOT EXISTS `index_listener_collection_items_bookId` " +
                         "ON `listener_collection_items` (`bookId`)"
                 )
             }
         }

         internal val MIGRATION_29_30 = object : Migration(29, 30) {
             override fun migrate(db: SupportSQLiteDatabase) {
                 db.execSQL(
                     "CREATE TABLE IF NOT EXISTS `embedding_vectors` (" +
                         "`workId` TEXT NOT NULL, `textHash` TEXT NOT NULL, " +
                         "`vector` BLOB NOT NULL, `updatedAt` INTEGER NOT NULL, " +
                         "PRIMARY KEY(`workId`))"
                 )
             }
         }
     }
}
