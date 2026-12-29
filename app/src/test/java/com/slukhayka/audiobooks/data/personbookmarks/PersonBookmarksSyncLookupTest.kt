package com.slukhayka.audiobooks.data.personbookmarks

import com.slukhayka.audiobooks.data.db.PersonBookmarkEntity
import com.slukhayka.audiobooks.data.db.PersonRole
import org.junit.Assert.assertSame
import org.junit.Test

class PersonBookmarksSyncLookupTest {
    @Test
    fun `index matches first local row for each role and id including duplicates and misses`() {
        val rows = List(120) { i ->
            PersonBookmarkEntity(
                kind = PersonRole.entries[i % 2].storageValue, id = (i % 17).toString(),
                displayName = "Особа $i", normalizedName = "особа $i",
                createdAt = i.toLong(), updatedAt = (120 - i).toLong()
            )
        }
        for (local in listOf(emptyList(), rows.take(1), rows, rows.reversed())) {
            val index = local.firstBookmarksByKey()
            for (role in PersonRole.entries) {
                for (id in 0..17) {
                    val key = role.storageValue to id.toString()
                    val expected = local.firstOrNull { it.kind == key.first && it.id == key.second }
                    assertSame(expected, index[key])
                }
            }
        }
    }
}
