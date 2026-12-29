package com.slukhayka.audiobooks.data.db

import android.content.Context
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * #1465 — the P0 that reached the owner: a library saved before `origin` existed came back
 * as ONE visible book out of 211.
 *
 * Measured on the owner's phone (schema 26, 211 `library_entries`, 1 favourite, 0 listening
 * progress): `MIGRATION_54_55` promotes only rows with listening evidence, so 210 rows keep
 * `origin = 'UNKNOWN'` and the library query — which filters on
 * `origin IN ('EXPLICIT_SAVE','EXPLICIT_IMPORT')` — hides them forever.
 *
 * The 55→56 repair must restore even entries without listening evidence.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class LegacyLibraryRestoreMigrationTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    /**
     * The owner's real shape, not a convenient one: many books, almost no listening
     * evidence. A fixture with one favourite and one listened book would pass before the repair,
     * which is exactly how the regression shipped.
     */
    private val seededBooks = 211

    private fun schema(fileName: String): JSONObject {
        val relative = "schemas/com.slukhayka.audiobooks.data.db.AudiobookDatabase/$fileName"
        val file = listOf(File(relative), File("app/$relative")).first { it.isFile }
        return JSONObject(file.readText()).getJSONObject("database")
    }

    /** Opens a real schema-46 database from the checked-in JSON schema, then seeds it. */
    private fun openV46(name: String): SupportSQLiteOpenHelper {
        val schema46 = schema("46.json")
        return FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context).name(name)
                .callback(object : SupportSQLiteOpenHelper.Callback(46) {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        val entities = schema46.getJSONArray("entities")
                        for (i in 0 until entities.length()) {
                            val entity = entities.getJSONObject(i)
                            val table = entity.getString("tableName")
                            db.execSQL(entity.getString("createSql").replace("\${TABLE_NAME}", table))
                            val indices = entity.optJSONArray("indices") ?: continue
                            for (j in 0 until indices.length()) {
                                db.execSQL(
                                    indices.getJSONObject(j).getString("createSql")
                                        .replace("\${TABLE_NAME}", table)
                                )
                            }
                        }
                        val setup = schema46.getJSONArray("setupQueries")
                        for (i in 0 until setup.length()) db.execSQL(setup.getString(i))

                        // The owner's library as it was at schema 26/46: many rows, no favourite
                        // except one, no playback progress at all. `downloadProgress` has no
                        // DEFAULT in this schema, so it must be supplied or the fixture itself
                        // throws SQLiteConstraintException instead of proving anything.
                        for (i in 0 until seededBooks) {
                            db.execSQL(
                                "INSERT INTO works (id, mergeKey, title, author, addedAt) " +
                                    "VALUES ('w$i', 'key$i', 'Book $i', 'A', 1700000000000)"
                            )
                            db.execSQL(
                                "INSERT INTO audiobooks " +
                                    "(id, title, author, narrator, description, coverDrawableRes, " +
                                    "genre, sourceUrl, isDownloaded, totalDurationSeconds, " +
                                    "totalChapters, rating) " +
                                    "VALUES ('e$i', 'Book $i', 'A', 'N', 'D', 0, 'G', '', 0, 0, 0, 0.0)"
                            )
                            db.execSQL(
                                "INSERT INTO library_entries " +
                                    "(id, workId, isFavorite, createdAt, downloadProgress) " +
                                    "VALUES ('e$i', 'w$i', ${if (i == 0) 1 else 0}, " +
                                    "${1700000000000L + i}, 0.0)"
                            )
                        }
                    }

                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                }).build()
        ).also { it.writableDatabase }
    }

    private val migrations46ToCurrent = arrayOf(
        AudiobookDatabase.MIGRATION_46_47,
        AudiobookDatabase.MIGRATION_47_48,
        AudiobookDatabase.MIGRATION_48_49,
        AudiobookDatabase.MIGRATION_49_50,
        AudiobookDatabase.MIGRATION_50_51,
        AudiobookDatabase.MIGRATION_51_52,
        AudiobookDatabase.MIGRATION_52_53,
        AudiobookDatabase.MIGRATION_53_54,
        AudiobookDatabase.MIGRATION_54_55,
        AudiobookDatabase.MIGRATION_55_56, AudiobookDatabase.MIGRATION_56_57, AudiobookDatabase.MIGRATION_57_58, AudiobookDatabase.MIGRATION_58_59,
    )

    private fun restore(
        name: String,
        seed: (SupportSQLiteDatabase) -> Unit = {},
        verify: suspend (AudiobookDao) -> Unit,
    ) {
        context.deleteDatabase(name)
        try {
            openV46(name).use { seed(it.writableDatabase) }
            val db = Room.databaseBuilder(context, AudiobookDatabase::class.java, name)
                .addMigrations(*migrations46ToCurrent)
                .allowMainThreadQueries()
                .build()
            try {
                runBlocking { verify(db.audiobookDao()) }
            } finally {
                db.close()
            }
        } finally {
            context.deleteDatabase(name)
        }
    }

    @Test
    fun `every book saved before origin existed is visible in the library after migration`() {
        restore("legacy-restore.db") { dao ->
            val books = dao.getPersonalAudiobooksOnce()
            assertEquals(seededBooks, books.size)
            assertEquals(
                (0 until seededBooks).associate { "e$it" to "w$it" },
                books.associate { it.id to it.workId },
            )
            assertEquals("e0", books.single { it.isFavorite }.id)
        }
    }

    @Test
    fun `restored bookmark and listening position belong to the same personal book`() {
        restore("legacy-restore-progress.db", seed = { db ->
            db.execSQL(
                "INSERT INTO editions (id, workId, language, narrator, totalChapters, totalDurationSeconds) " +
                    "VALUES ('edition1', 'e1', 'uk', 'N', 1, 600)"
            )
            db.execSQL(
                "INSERT INTO bookmarks (bookId, editionId, chapterIndex, chapterTitle, timestampSeconds, note, createdAt) " +
                    "VALUES ('e1', 'edition1', 0, 'Chapter', 42, 'Remember', 1700000000002)"
            )
            db.execSQL(
                "INSERT INTO playback_progress (editionId, bookId, currentChapterIndex, currentPositionSeconds, " +
                    "lastListenedAt, isCompleted, preferredSpeed) " +
                    "VALUES ('edition1', 'e1', 0, 123, 1700000000003, 0, 1.25)"
            )
        }) { dao ->
            val book = dao.getPersonalAudiobooksOnce().single { it.workId == "w1" }
            assertEquals("e1", book.id)
            assertEquals(1.25f, book.preferredSpeed)
            val bookmark = dao.getBookmarksForBookSync(book.id).single()
            assertEquals("edition1", bookmark.editionId)
            assertEquals(42L, bookmark.timestampSeconds)
            assertEquals("Remember", bookmark.note)
            val progress = checkNotNull(dao.getPlaybackProgressSync(book.id))
            assertEquals("edition1", progress.editionId)
            assertEquals(123L, progress.currentPositionSeconds)
        }
    }
}
