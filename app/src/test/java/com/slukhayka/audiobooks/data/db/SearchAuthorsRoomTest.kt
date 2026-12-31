package com.slukhayka.audiobooks.data.db

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.slukhayka.audiobooks.data.authors.AuthorSummary
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = android.app.Application::class)
class SearchAuthorsRoomTest {
    private lateinit var db: AudiobookDatabase
    private lateinit var dao: AudiobookDao

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), AudiobookDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        dao = db.audiobookDao()
    }

    @After
    fun tearDown() = db.close()

    @Test
    fun `лічить твори один раз і відкидає сиріт до застосування ліміту`() = runBlocking {
        dao.applyAuthorIndexRows(
            authors = listOf(
                AuthorFacetEntity("z", "Бета", "бета", 0),
                AuthorFacetEntity("b", "Альфа II", "альфа", 0),
                AuthorFacetEntity("a", "Альфа I", "альфа", 0),
                AuthorFacetEntity("empty", "Абетка", "абетка", 0)
            ),
            aliases = listOf(
                alias("empty", "ол"), alias("missing", "ол"),
                alias("b", "ол"), alias("a", "олена"), alias("z", "олег"),
                alias("a", "олена", "2"), alias("a", "олена", "3"), alias("a", "оля")
            ),
            works = listOf(
                WorkFacetEntity("1", "a", 0), WorkFacetEntity("2", "a", 0),
                WorkFacetEntity("3", "b", 0), WorkFacetEntity("4", "z", 0),
                WorkFacetEntity("5", "missing", 0), WorkFacetEntity("6", null, 0)
            )
        )
        val expected = listOf(
            AuthorSummary("a", "Альфа I", "альфа", 2),
            AuthorSummary("b", "Альфа II", "альфа", 1),
            AuthorSummary("z", "Бета", "бета", 1)
        )
        for (limit in 0..4) {
            assertEquals(expected.take(limit), dao.searchAuthors("ол", "ол\uFFFF", limit))
        }
    }

    @Test
    fun `діапазон включає нижню межу і виключає верхню`() = runBlocking {
        val names = listOf("ок", "ол", "оля", "ол\uFFFF", "ом")
        dao.applyAuthorIndexRows(
            authors = names.map { AuthorFacetEntity(it, it, it, 0) },
            aliases = names.map { alias(it, it) },
            works = names.map { WorkFacetEntity(it, it, 0) }
        )
        assertEquals(listOf("ол", "оля"), dao.searchAuthors("ол", "ол\uFFFF", 6).map { it.id })
        assertEquals(emptyList<AuthorSummary>(), dao.searchAuthors("п", "п\uFFFF", 6))
    }

    private fun alias(id: String, name: String, source: String = "1") =
        AuthorAliasEntity(id, name, name, source, 0)
}
