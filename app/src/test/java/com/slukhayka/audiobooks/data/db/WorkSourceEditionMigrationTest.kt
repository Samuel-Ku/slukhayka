package com.slukhayka.audiobooks.data.db

import android.content.Context
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class WorkSourceEditionMigrationTest {
    @Test
    fun `57 to 58 preserves legacy carriers library and listening state without guessing a rendition`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "work-source-edition-57.db"
        context.deleteDatabase(name)
        val relative = "schemas/com.slukhayka.audiobooks.data.db.AudiobookDatabase/57.json"
        val schema = JSONObject(listOf(File(relative), File("app/$relative")).first { it.isFile }.readText())
            .getJSONObject("database")
        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context).name(name)
                .callback(object : SupportSQLiteOpenHelper.Callback(57) {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        val entities = schema.getJSONArray("entities")
                        for (i in 0 until entities.length()) {
                            val entity = entities.getJSONObject(i)
                            val table = entity.getString("tableName")
                            db.execSQL(entity.getString("createSql").replace("${'$'}{TABLE_NAME}", table))
                            val indices = entity.optJSONArray("indices") ?: continue
                            for (j in 0 until indices.length()) {
                                db.execSQL(indices.getJSONObject(j).getString("createSql").replace("${'$'}{TABLE_NAME}", table))
                            }
                        }
                        val setup = schema.getJSONArray("setupQueries")
                        for (i in 0 until setup.length()) db.execSQL(setup.getString(i))
                        db.execSQL("INSERT INTO works VALUES ('work','key','Кобзар','Тарас Шевченко',NULL,NULL,NULL,NULL,11)")
                        db.execSQL("INSERT INTO work_sources VALUES ('first','work','first','https://first.test/book',0,'cover',1200,12,'Опис')")
                        db.execSQL("INSERT INTO work_sources VALUES ('second','work','second','https://second.test/book',1,NULL,NULL,13,NULL)")
                        db.execSQL("INSERT INTO audiobooks (id,title,author,narrator,description,coverDrawableRes,coverImageUrl,genre,sourceUrl,isDownloaded,totalDurationSeconds,totalChapters,rating) VALUES ('book','Кобзар','Тарас Шевченко','Голос','','0',NULL,'','https://first.test/book',0,1200,3,0)")
                        db.execSQL("INSERT INTO library_entries (id,workId,origin,isFavorite,createdAt,downloadProgress,downloadState) VALUES ('book','work','EXPLICIT_SAVE',1,123,0.5,'IDLE')")
                        db.execSQL("INSERT INTO editions VALUES ('edition','book','uk','Голос',3,1200,14)")
                        db.execSQL("INSERT INTO playback_progress (editionId,bookId,currentChapterIndex,currentPositionSeconds,lastListenedAt,isCompleted,preferredSpeed) VALUES ('edition','book',2,37,789,0,1.5)")
                        db.execSQL("INSERT INTO bookmarks (bookId,editionId,chapterIndex,chapterTitle,timestampSeconds,note,createdAt) VALUES ('book','edition',2,'Розділ',37,'Нотатка',456)")
                    }
                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                }).build()
        )
        val tables = listOf("works", "audiobooks", "library_entries", "editions", "playback_progress", "bookmarks")
        val before = tables.associateWith { snapshot(helper.writableDatabase, "SELECT * FROM $it") }
        val carriers = snapshot(helper.writableDatabase, "SELECT * FROM work_sources ORDER BY id")
        helper.close()
        val migrated = Room.databaseBuilder(context, AudiobookDatabase::class.java, name)
            .addMigrations(AudiobookDatabase.MIGRATION_57_58, AudiobookDatabase.MIGRATION_58_59).allowMainThreadQueries().build()
        try {
            val sql = migrated.openHelper.writableDatabase
            tables.forEach { assertEquals(it, before.getValue(it), snapshot(sql, "SELECT * FROM $it")) }
            val after = snapshot(sql, "SELECT * FROM work_sources ORDER BY id")
            assertEquals(carriers, after.map { it.dropLast(2) })
            after.forEach { assertNull(it[it.lastIndex - 1]); assertEquals("0", it.last()) }
            // No URL-based backfill, even where an old card and Edition appear to match.
            assertEquals(2, after.size)
            sql.query("PRAGMA foreign_key_check").use { assertEquals(0, it.count) }
            sql.execSQL("UPDATE work_sources SET editionEvidenceConflict=1 WHERE id='first'")
            kotlinx.coroutines.runBlocking {
                val dao = migrated.audiobookDao()
                val conflicted = dao.getWorkSourceById("first")!!
                org.junit.Assert.assertTrue(conflicted.editionEvidenceConflict)
                dao.upsertWorkSource(conflicted.copy(editionEvidenceConflict = false))
                org.junit.Assert.assertTrue(dao.getWorkSourceById("first")!!.editionEvidenceConflict)
                assertNull(dao.getWorkSourceById("first")!!.editionId)
            }
        } finally {
            migrated.close()
            context.deleteDatabase(name)
        }
    }

    private fun snapshot(db: SupportSQLiteDatabase, query: String): List<List<String?>> = db.query(query).use { cursor ->
        buildList {
            while (cursor.moveToNext()) add((0 until cursor.columnCount).map { if (cursor.isNull(it)) null else cursor.getString(it) })
        }
    }
}
