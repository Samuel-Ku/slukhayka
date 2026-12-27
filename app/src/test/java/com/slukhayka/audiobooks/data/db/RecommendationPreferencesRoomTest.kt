package com.slukhayka.audiobooks.data.db

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import com.slukhayka.audiobooks.testing.PartitionCoverageProbe
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.produceIn
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.AfterClass
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class RecommendationPreferencesRoomTest {
    companion object {
        @JvmStatic
        @AfterClass
        fun recordNativeWorkerIdentity() = NativeRoomWorkerIdentity.record()
    }
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun `mirror facts expose live unique genres without requiring a personal import`() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(context, AudiobookDatabase::class.java)
            .allowMainThreadQueries().build()
        try {
            val dao = db.audiobookDao()
            dao.upsertWork(WorkEntity("mirror", "novella", "Камінний хрест", "Василь Стефаник"))
            dao.upsertWork(WorkEntity("source-id", "", "Лісова пісня", "Леся Українка"))
            dao.upsertWork(WorkEntity("unknown", "", "Без даних", ""))
            dao.insertGenreFacets(listOf(
                GenreFacetEntity("n", "Новела", "новела"),
                GenreFacetEntity("d", "Драма", "драма")
            ))
            dao.insertWorkGenres(listOf(
                WorkGenreEntity("mirror", "n", "a"),
                WorkGenreEntity("mirror", "n", "b"),
                WorkGenreEntity("source-id", "d", "a")
            ))
            withTimeout(10_000) {
                val updates = dao.observeWorkFacts().produceIn(this)
                try {
                    val facts = updates.receive().associateBy { it.mergeKey }
                    assertEquals(setOf("novella", "source-id"), facts.keys)
                    assertEquals("Новела", facts.getValue("novella").genre)
                    assertEquals("Драма", facts.getValue("source-id").genre)
                    dao.deleteWorkGenresForSource("mirror", "a")
                    dao.deleteWorkGenresForSource("mirror", "b")
                    val remaining = updates.receiveAsFlow().first { rows -> rows.none { it.mergeKey == "novella" } }
                    assertEquals("source-id", remaining.single().mergeKey)
                } finally {
                    updates.cancel()
                }
            }
        } finally {
            db.close()
        }
    }

    @Test
    fun `a catalog description is usable before import and vanishes with its source`() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(context, AudiobookDatabase::class.java)
            .allowMainThreadQueries().build()
        try {
            val dao = db.audiobookDao()
            dao.upsertWork(WorkEntity("w", "shared", "Експедиція", "Автор"))
            val source = WorkSourceEntity("s", "w", "sluhayua", "https://example.org",
                catalogDescription = "Розкопки у пустелі")
            dao.upsertWorkSource(source)
            suspend fun blurb() = dao.observeWorkFacts().first().singleOrNull()?.description
            assertEquals("Розкопки у пустелі", blurb())
            assertTrue(dao.observeWorkFacts(withDescriptions = false).first().isEmpty())
            dao.upsertWorkSource(source.copy(catalogDescription = "Космічна подорож"))
            assertEquals("Космічна подорож", blurb())
            dao.deleteWorkSourcesForWork("w")
            assertEquals(null, blurb())
        } finally {
            db.close()
        }
    }

    @Test
    fun `a second source restores a recommendation and deleting the work removes it`() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(context, AudiobookDatabase::class.java)
            .allowMainThreadQueries().build()
        try {
            val dao = db.audiobookDao()
            dao.upsertWork(WorkEntity("w", "shared", "Чорна рада", "Пантелеймон Куліш"))
            dao.upsertWork(WorkEntity("single", "", "Новела", "Автор"))
            dao.upsertWorkSource(WorkSourceEntity("a", "w", "blocked", "https://a.example"))
            dao.upsertWorkSource(WorkSourceEntity("b", "single", "unknown", "https://b.example"))
            suspend fun visible(): List<String> {
                val blocked = dao.observeRefusedOnlyWorkKeys(listOf("blocked")).first()
                return dao.observeCatalogWorks().first().map { it.mergeKey.ifBlank { it.id } }
                    .filterNot { it in blocked }.sorted()
            }
            assertEquals(listOf("single"), visible())
            dao.upsertWorkSource(WorkSourceEntity("c", "w", "other", "https://c.example"))
            assertEquals(listOf("shared", "single"), visible())
            dao.insertTombstone(TombstoneEntity("w"))
            assertEquals(listOf("single"), visible())
        } finally {
            db.close()
        }
    }

    @Test
    fun `Room Robolectric partition contributes to merged coverage`() {
        assertEquals("room-robolectric", PartitionCoverageProbe.roomRobolectric())
    }

    @Test
    fun `migration 20 to 21 adds preferences without touching existing data`() {
        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context)
                .name("recommendation-migration-20-21.db")
                .callback(object : SupportSQLiteOpenHelper.Callback(20) {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        db.execSQL("CREATE TABLE sentinel (value TEXT NOT NULL)")
                        db.execSQL("INSERT INTO sentinel VALUES ('kept')")
                    }
                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                })
                .build()
        )
        val sqlite = helper.writableDatabase

        AudiobookDatabase.MIGRATION_20_21.migrate(sqlite)

        sqlite.query("SELECT value FROM sentinel").use { cursor ->
            cursor.moveToFirst()
            assertEquals("kept", cursor.getString(0))
        }
        sqlite.query("PRAGMA table_info(recommendation_preferences)").use { cursor ->
            val columns = mutableSetOf<String>()
            while (cursor.moveToNext()) columns += cursor.getString(cursor.getColumnIndexOrThrow("name"))
            assertEquals(setOf("kind", "targetKey", "sourceWorkId", "createdAt"), columns)
        }
        helper.close()
    }

    @Test
    fun `explicit feedback is idempotent reversible and reset is scoped`() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(context, AudiobookDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val dao = db.audiobookDao()
        val first = RecommendationPreferenceEntity(
            kind = RecommendationPreferenceEntity.HIDE_WORK,
            targetKey = "work",
            sourceWorkId = "work",
            createdAt = 1
        )

        dao.upsertRecommendationPreference(first)
        dao.upsertRecommendationPreference(first.copy(createdAt = 2))
        assertEquals(listOf(2L), dao.observeRecommendationPreferences().first().map { it.createdAt })

        dao.deleteRecommendationPreference(first.kind, first.targetKey)
        assertTrue(dao.observeRecommendationPreferences().first().isEmpty())

        dao.upsertRecommendationPreference(first)
        dao.clearRecommendationPreferences()
        assertTrue(dao.observeRecommendationPreferences().first().isEmpty())
        db.close()
    }
}
