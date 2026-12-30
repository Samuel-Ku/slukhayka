package com.slukhayka.audiobooks.data.search

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchMatchTest {
    private fun title(query: String, text: String) = SearchMatch.match(query, text, "", "", "")

    @Test
    fun `Latin prefix keeps silent signs mixed words and the variant limit`() {
        fun indexed(query: String, word: String) =
            SearchMatch.matchIndexed(listOf(query), word, "", "", "")

        assertEquals(SearchMatch.Result(12, "ьъгора"), indexed("gora", "ьъгора"))
        assertEquals(SearchMatch.Result(12, "vідьмак"), indexed("vidmak", "vідьмак"))
        assertNull(indexed("vidmak", "ьъьъ"))
        // The last two в already use all four slots for the initial v.
        assertNull(indexed("wava", "вавав"))
        assertEquals(SearchMatch.Result(12, "вавав"), indexed("vawa", "вавав"))
    }

    @Test
    fun `inverse retains ambiguous Ukrainian letters within a fixed budget`() {
        assertTrue("українка" in SearchMatch.cyrillicCandidates("ukrainka"))
        assertTrue("михайло" in SearchMatch.cyrillicCandidates("mykhailo"))
        assertNotNull(title("ukrainka", "Українка"))
        assertNotNull(title("mykhailo", "Михайло"))
        for (token in listOf("iiii", "yiyi".repeat(32), "shch".repeat(32))) {
            val candidates = SearchMatch.cyrillicCandidates(token)
            assertTrue(candidates.size <= 8)
            assertEquals(candidates.distinct(), candidates)
        }
        assertTrue(SearchMatch.cyrillicCandidates("i".repeat(129)).isEmpty())
        for (token in listOf("lis", "and", "near", "or", "not", "book1", "книга")) {
            assertTrue(SearchMatch.cyrillicCandidates(token).isEmpty())
        }
    }

    @Test
    fun `Latin transliteration finds Ukrainian words after direct matches`() {
        val direct = SearchMatch.match("shevchenko", "", "Shevchenko", "", "")!!
        val transliterated = SearchMatch.match("shevchenko", "Кобзар", "Тарас Шевченко", "", "")!!
        assertTrue(direct.rank < transliterated.rank)
        assertEquals("шевченко", transliterated.correction)
        assertNotNull(title("lisova", "Лісова пісня"))
        assertNotNull(SearchMatch.match("kobzar shevch", "Кобзар", "Тарас Шевченко", "", ""))
        assertTrue(SearchMatch.matchesAnyToken(SearchMatch.tokens("nachytuvach"), "Начитувач"))
        assertNull(title("lis", "Лісова пісня"))
        assertNull(title("shevchnko", "Шевченко"))
        assertNull(title("12345", "123467"))
    }

    @Test
    fun `fixed prefix typo cases find the unfinished title`() {
        val cases = listOf(
            "кобсаре" to "Кобзареві думи", // substitution
            "кобзааре" to "Кобзареві думи", // insertion
            "кобаре" to "Кобзареві думи", // deletion
            "кобзрае" to "Кобзареві думи" // transposition
        )
        for ((query, expected) in cases) {
            val result = title(query, expected)
            assertNotNull("$query -> $expected", result)
            assertEquals(2, result?.rank)
            assertEquals("кобзареві", result?.correction)
        }
    }

    @Test
    fun `direct exact and prefix matches rank before corrected prefixes`() {
        assertEquals(0, title("кобзар", "Кобзар")?.rank)
        assertEquals(1, title("кобзаре", "Кобзареві думи")?.rank)
        assertEquals(2, title("кобсаре", "Кобзареві думи")?.rank)
        assertNull(title("кобзаре", "Кобзареві думи")?.correction)
    }

    @Test
    fun `one corrected prefix can combine with another field`() {
        val result = SearchMatch.match("кобсаре шевч", "Кобзареві думи", "Тарас Шевченко", "", "")
        assertNotNull(result)
        assertEquals("кобзареві шевч", result?.correction)
    }

    @Test
    fun `two corrected tokens and two edits in one token remain rejected`() {
        assertNull(title("кобсаре думм", "Кобзареві думи"))
        assertNull(title("тобсаре", "Кобзареві думи"))
        assertNull(title("ко", "Лісова пісня"))
        assertNull(title("", "Кобзареві думи"))
    }

    @Test
    fun `short tokens keep direct prefixes and whole word corrections`() {
        assertEquals(1, title("ліс", "Лісова пісня")?.rank)
        assertEquals(2, title("мир", "Мір")?.rank)
        assertEquals(2, title("ліса", "Ліси")?.rank)
        assertNull(title("ліс", "Література"))
        assertNull(title("мир", "Мистецтво"))
        assertNull(title("ліси", "Лісовий"))
        assertEquals(2, title("кобса", "Кобзареві думи")?.rank)
    }

    @Test
    fun `a typo can end at the word boundary without consuming the next letter`() {
        fun indexed(query: String, word: String) =
            SearchMatch.matchIndexed(listOf(query), word, "", "", "")

        assertEquals(SearchMatch.Result(2, "їжак"), indexed("їжка", "їжак"))
        assertEquals(SearchMatch.Result(2, "їжак"), indexed("їжаку", "їжак"))
        assertEquals(SearchMatch.Result(2, "їжачок"), indexed("їжчок", "їжачок"))
        assertEquals(SearchMatch.Result(2, "їжачкові"), indexed("їжачок", "їжачкові"))
        assertNull(indexed("іжачу", "їжачкові"))
        assertNull(indexed("їжчок", "їжачок٢"))
    }

    @Test
    fun `numeric tokens keep direct prefixes without corrections`() {
        assertEquals(1, title("12345", "123456")?.rank)
        assertNull(title("12345", "12344"))
        assertNull(title("Рік 2031", "Рік 2030"))
        assertFalse(SearchMatch.matchesAnyToken(SearchMatch.tokens("2031"), "2030"))
        assertNull(title("12345", "123467"))
    }

    @Test
    fun `narrator prefilter keeps short and numeric token precision`() {
        assertTrue(SearchMatch.matchesAnyToken(SearchMatch.tokens("ліс"), "Лісовий"))
        assertTrue(SearchMatch.matchesAnyToken(SearchMatch.tokens("мир"), "Мір"))
        assertFalse(SearchMatch.matchesAnyToken(SearchMatch.tokens("ліс"), "Література"))
        assertFalse(SearchMatch.matchesAnyToken(SearchMatch.tokens("мир"), "Мистецтво"))
        assertFalse(SearchMatch.matchesAnyToken(SearchMatch.tokens("ліси"), "Лісовий"))
        assertFalse(SearchMatch.matchesAnyToken(SearchMatch.tokens("12345"), "123467"))
    }

    @Test
    fun `owned narrator prefilter shares the same typo prefix rule`() {
        val tokens = SearchMatch.tokens("начитувча")
        assertTrue(SearchMatch.matchesAnyToken(tokens, "Іван Начитувачевський"))
        assertNotNull(SearchMatch.matchIndexed(tokens, "кобзар", "тарас шевченко", "", "Іван Начитувачевський"))
        assertFalse(SearchMatch.matchesAnyToken(SearchMatch.tokens("ночитувчя"), "Іван Начитувачевський"))
    }

    @Test
    fun localVariantsAreBoundedAndNeverReplaceExactTitles() {
        for ((query, expected) in listOf(
            "pyf[fh" to "Знахар", "ntvyf dt;f" to "Темна вежа",
            "aivenho" to "Айвенго",
            "ідьм" to "Відьма і чаклун", "Зцщхар" to "Знахар"
        )) {
            assertNotNull(query, title(query, expected))
            assertEquals(0, title(query, query)?.rank)
        }
        assertNotNull(title("Мандрівка", "Сонячні дні: Мандрівка"))
        assertNotNull(title("Експедиція", "Далекі світи: Експедиція"))
        assertNull(title("Winter journey", "Зимова подорож"))
        assertTrue("айвенго" in SearchMatch.cyrillicCandidates("aivenho"))
        assertNull(title("Кбзр", "Кобзар"))
        assertNull(title("78912345", "78912005"))
        assertNotNull(SearchMatch.match("Доленга Мостович", "Знахар", "Тадеуш Доленга-Мостович", "", ""))
        val longQuery = "один ".repeat(20)
        assertEquals(20, SearchMatch.tokens(longQuery).size)
        assertEquals(10, SearchIndexNormalize.matchQuery(longQuery)!!.split(' ').size)
    }
    @Test fun `short transliteration needs a proven long Cyrillic anchor in the phrase`() {
        assertNotNull(title("nich u lisakh", "Ніч у лісах"))
        assertNull(title("nich u lisakh", "Ніч уява лісах"))
        assertNull(title("dim za richkoiu", "Дім завжди річкою"))
        assertNotNull(title("dim za richkoiu", "Дім за річкою"))
        assertNotNull(title("my i zorianyi sad", "Ми і зоряний сад"))
        assertNull(title("dim", "Дім"))
        assertNull(title("u", "У"))
        assertNull(title("garden za", "Garden за"))
        assertNull(title("richkoiu or", "Річкою ор"))
        assertNull(title("richkoiu 12", "Річкою 13"))
        assertEquals(0, title("garden of stars", "Garden of stars")!!.rank)
    }

}
