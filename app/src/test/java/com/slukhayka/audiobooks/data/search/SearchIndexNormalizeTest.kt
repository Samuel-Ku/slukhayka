package com.slukhayka.audiobooks.data.search

import org.junit.Assert.assertFalse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure JVM tests for the two-sided index fold (#823): the write side and
 * the query side share one fold, so what enumeration stores is what the
 * listener's keystrokes become.
 */
class SearchIndexNormalizeTest {

    @Test
    fun `title and query preserve meaningful post separator words`() {
        assertEquals("ґенкі глаз шторму", SearchIndexNormalize.searchableTitleField("Ґенкі: Глаз шторму"))
        assertEquals("ґенкі* глаз* шторму*", SearchIndexNormalize.matchQuery("Ґенкі: Глаз шторму"))
        assertEquals("хроніки корума меч", SearchIndexNormalize.searchableTitleField("Хроніки Корума — Меч"))
        assertEquals("хроніки* корума* меч*", SearchIndexNormalize.matchQuery("Хроніки Корума: Меч"))
        assertEquals("пасажир", SearchIndexNormalize.searchableTitleField("Пасажир - аудіокнига слухати онлайн"))
    }

    @Test
    fun `ambiguous inverse candidates reach FTS within the expression budget`() {
        val query = SearchIndexNormalize.matchQuery("ukrainka mykhailo")!!
        assertTrue(query.contains("українка*"))
        assertTrue(query.contains("михайло*"))
        assertTrue(query.startsWith("(ukrainka* OR "))
        val capped = SearchIndexNormalize.matchQuery(List(100) { "iiii" }.joinToString(" "), 100)!!
        assertEquals(90, capped.count { it == '*' })
        assertEquals("\"near\"", SearchIndexNormalize.matchQuery("near"))
    }

    @Test
    fun `titles keep annotations for search while title identity still ignores them`() {
        val title = "Кобзар (вибране)"
        assertEquals("кобзар вибране", SearchIndexNormalize.searchableTitleField(title))
        assertEquals("кобзар", SearchIndexNormalize.titleField(title))
        assertEquals("кобзар* вибр*", SearchIndexNormalize.matchQuery("Кобзар (вибр"))
        assertEquals("кобзар* вибране*", SearchIndexNormalize.matchQuery(title))
    }

    @Test
    fun `person fold lowercases without guessing`() {
        assertEquals("тарас шевченко", SearchIndexNormalize.personField("Тарас Шевченко"))
    }

    @Test
    fun `blank fields fold to empty, never null`() {
        assertEquals("", SearchIndexNormalize.searchableTitleField(null))
        assertEquals("", SearchIndexNormalize.searchableTitleField("   "))
        assertEquals("", SearchIndexNormalize.personField(null))
    }

    @Test
    fun `query becomes one bare prefix term per token`() {
        assertEquals("кобз*", SearchIndexNormalize.matchQuery("кобз"))
        assertEquals("тарас* шевч*", SearchIndexNormalize.matchQuery("  Тарас   Шевч "))
    }

    @Test
    fun `fts operator words stay quoted exact`() {
        assertEquals("\"not\"", SearchIndexNormalize.matchQuery("not"))
        assertEquals("книга* \"or\"", SearchIndexNormalize.matchQuery("книга or"))
    }

    @Test
    fun `rank exact before prefix before rest`() {
        assertEquals(0, SearchIndexNormalize.rankMatch("кобзар", "тарас шевченко", "кобзар"))
        assertEquals(1, SearchIndexNormalize.rankMatch("кобзареві шляхи", "іван франко", "кобзар"))
        assertEquals(1, SearchIndexNormalize.rankMatch("вечори", "тарас кобзарчук", "тарас"))
        assertEquals(2, SearchIndexNormalize.rankMatch("великий кобзар", "леся українка", "кобзар"))
        assertEquals(2, SearchIndexNormalize.rankMatch("", "тарас шевченко", "кобзар"))
        assertEquals(2, SearchIndexNormalize.rankMatch("кобзар", "тарас шевченко", ""))
    }

    @Test
    fun `blank query matches nothing`() {
        assertNull(SearchIndexNormalize.matchQuery(""))
        assertNull(SearchIndexNormalize.matchQuery("   "))
        assertNull(SearchIndexNormalize.matchQuery("—"))
    }
    @Test fun `phrase index expansion includes short transliteration but preserves standalone and special tokens`() {
        val phrase = SearchIndexNormalize.matchQuery("nich u lisakh")!!
        assertTrue("ніч*" in phrase)
        assertTrue("у" in phrase.split(' ', '(', ')'))
        assertFalse("у*" in phrase)
        assertEquals("lis*", SearchIndexNormalize.matchQuery("lis"))
        val guarded = SearchIndexNormalize.matchQuery("richkoiu OR 12")!!
        assertTrue("\"or\"" in guarded)
        assertTrue(guarded.endsWith("12*"))
        assertFalse("ор*" in guarded)
        val unseen = SearchIndexNormalize.matchQuery("dim za richkoiu")!!
        assertTrue("дім" in unseen)
        assertFalse("дім*" in unseen)
        assertTrue("за" in unseen)
        assertFalse("за*" in unseen)
    }

}
