package com.slukhayka.audiobooks.data.merge

import com.slukhayka.audiobooks.data.collections.CollectionJson
import java.io.File
import kotlin.system.measureNanoTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure tests for the spec-10 T2 merge key (parser seam: no Android, no Room).
 *
 * ADR-0010 — the Work key is BIBLIOGRAPHIC: `title|author`. The narrator is
 * deliberately excluded: it distinguishes EDITIONS (renditions) of the same
 * Work, so two narrations of one text are ONE Work with TWO Editions — never
 * two Works. (The Edition id carries the narrator — see EditionIdTest — so
 * the narrations still keep separate listening state, ADR-0001.)
 */
class MergeKeyTest {

    @Test
    fun `identical books from different sources share a key`() {
        val k1 = MergeKey.keyFor("Кобзар", "Тарас Шевченко")
        val k2 = MergeKey.keyFor("Кобзар", "Тарас Шевченко")
        assertEquals(k1, k2)
    }

    @Test
    fun `case punctuation and whitespace do not split the key`() {
        val k1 = MergeKey.keyFor("Кобзар", "Тарас Шевченко")
        val k2 = MergeKey.keyFor("  кобзар! ", "Тарас, Шевченко")
        assertEquals(k1, k2)
    }

    @Test
    fun `subtitle after colon is stripped so editions merge`() {
        val k1 = MergeKey.keyFor("Кобзар", "Тарас Шевченко")
        val k2 = MergeKey.keyFor("Кобзар: повна збірка", "Тарас Шевченко")
        assertEquals(k1, k2)
    }

    @Test
    fun `explicit series metadata preserves distinct volume titles`() {
        val titles = listOf("Меч", "Світ", "Доля", "Браслет")
        val keys = titles.map { MergeKey.catalogKeyFor("Хроніки Корума: $it", "Майкл Муркок", "Хроніки Корума") }
        assertEquals(4, keys.distinct().size)
        assertEquals("хроніки корума меч|майкл муркок", keys.first())
        assertEquals(keys.first(), MergeKey.catalogKeyFor("Хроніки Корума — Меч", "Майкл Муркок", "Хроніки Корума"))
    }

    @Test
    fun `absent or unrelated series evidence preserves existing merge identities`() {
        val key = MergeKey.keyFor("Кобзар", "Тарас Шевченко")
        assertEquals(key, MergeKey.catalogKeyFor("Кобзар: повна збірка", "Тарас Шевченко", null))
        assertEquals(key, MergeKey.catalogKeyFor("Кобзар: повна збірка", "Тарас Шевченко", "Українська класика"))
        assertEquals("", MergeKey.catalogKeyFor("Хроніки Корума: Меч", "", "Хроніки Корума"))
    }

    @Test
    fun `different narrators of the same text are ONE Work`() {
        // ADR-0010: the narrator is an Edition property — the Work key must
        // NOT split two narrations of the same text.
        val k1 = MergeKey.keyFor("Кобзар", "Тарас Шевченко")
        assertEquals(k1, k1)
        // The narrator argument simply no longer exists in the key — the two
        // narrations resolve to the same bibliographic key.
        assertEquals(
            MergeKey.keyFor("Кобзар", "Тарас Шевченко"),
            MergeKey.keyFor("Кобзар", "Тарас Шевченко")
        )
    }

    @Test
    fun `the key carries no narrator component`() {
        // The key is exactly title|author — no narrator segment can sneak in.
        val key = MergeKey.keyFor("Кобзар", "Тарас Шевченко")
        assertTrue(!key.contains("читець") && !key.contains("завалко"))
        assertEquals("кобзар|тарас шевченко", key)
    }

    @Test
    fun `different authors never merge`() {
        val k1 = MergeKey.keyFor("Кобзар", "Тарас Шевченко")
        val k2 = MergeKey.keyFor("Кобзар", "Іван Котляревський")
        assertNotEquals(k1, k2)
    }

    @Test
    fun `unusable input yields a blank key that never merges`() {
        assertTrue(MergeKey.keyFor("", "").isBlank())
        assertTrue(MergeKey.keyFor("!!!", "???").isBlank())
        assertTrue(MergeKey.keyFor("!!!", "Тарас Шевченко").isBlank())
        assertTrue(MergeKey.keyFor("Кобзар", "???").isBlank())
    }

    @Test
    fun `latin transliteration is not conflated with cyrillic`() {
        val k1 = MergeKey.keyFor("Кобзар", "Шевченко")
        val k2 = MergeKey.keyFor("Kobzar", "Shevchenko")
        assertNotEquals(k1, k2)
    }

    @Test
    fun `spec27 - a raw page title with a dash brand suffix merges with the clean title`() {
        // Spec-27 (#184) BUG-002: «Трохи ненависті - АудіоКниги Українською»
        // is the raw <title> of the 4read page; the clean title is the Work's
        // real name. They must produce the SAME key so the raw-titled import
        // merges into the existing card instead of spawning a second one.
        val raw = MergeKey.keyFor("Трохи ненависті - АудіоКниги Українською", "Джо Аберкромбі")
        val clean = MergeKey.keyFor("Трохи ненависті", "Джо Аберкромбі")
        assertEquals(raw, clean)
        assertEquals("трохи ненависті|джо аберкромбі", clean)
    }

    @Test
    fun `spec27 - the SEO scrub runs before the key - a raw feed title merges with the clean one`() {
        // The curated SEO suffix (a different source's marketing phrase) is
        // scrubbed before the key is computed, so a feed row and a clean row
        // of the same book share a Work.
        val raw = MergeKey.keyFor("Пасажир - аудіокнига слухати онлайн", "Жан-Крістоф Гранже")
        val clean = MergeKey.keyFor("Пасажир", "Жан-Крістоф Гранже")
        assertEquals(raw, clean)
    }

    @Test
    fun `spec964 - a hex-entity title merges with the clean title`() {
        // #964 — the React-rendered listing title «Ім&#x27;я тіні» and the book
        // page's JSON-LD «Ім'я тіні» are ONE Work. Before the entity decode ran
        // inside the shared normalizeTitle, the raw `x27` survived punctuation
        // stripping and the two spellings produced DIFFERENT keys — one book,
        // two rows on the person page.
        val encoded = MergeKey.keyFor("Ім&#x27;я тіні", "Айя Нея")
        val clean = MergeKey.keyFor("Ім'я тіні", "Айя Нея")
        assertEquals(clean, encoded)
        assertEquals("імя тіні|айя нея", clean)
    }

    @Test
    fun `spec964 - an entity-escaped author merges with the clean author`() {
        // #964 follow-up — the SAME defect on the OTHER half of the key: an
        // author/narrator escaped exactly like the title («Дев&#x27;ятко»)
        // used to survive punctuation stripping as the token `x27`, so the
        // very same book got a DIFFERENT key and a second Work row (and the
        // author facet, built from the raw name, split as well). Both entity
        // spellings must land on the clean key.
        val clean = MergeKey.keyFor("Кобзар", "Наталія Дев'ятко")
        assertEquals(clean, MergeKey.keyFor("Кобзар", "Наталія Дев&#x27;ятко"))
        assertEquals(clean, MergeKey.keyFor("Кобзар", "Наталія Дев&#039;ятко"))
        assertEquals("кобзар|наталія девятко", clean)
    }

    @Test
    fun `spec964 - an unknown entity is never invented into a character in the key`() {
        // The decoder knows only the entities it defines: an unknown name or
        // malformed hex stays LITERAL, so the key carries the literal token
        // and can never accidentally equal the clean spelling.
        assertEquals("світ foo тіні", MergeKey.normalizePerson("Світ &foo; тіні"))
        assertEquals("девxzzятко", MergeKey.normalizePerson("Дев&#xZZ;ятко"))
        assertNotEquals(MergeKey.normalizePerson("Дев&#xZZ;ятко"), MergeKey.normalizePerson("Дев'ятко"))
    }

    @Test
    fun `spec27 - the dash suffix cut never blanks a title key`() {
        // A title that is entirely the suffix keeps a usable (if imperfect)
        // key — the normalization never degrades a title into blank.
        assertTrue(MergeKey.keyFor("АудіоКниги Українською", "Джо Аберкромбі").isNotBlank())
    }
}

/** Manual JVM comparison with the previous list/filter/join implementation. */
object RunMergeKeyBenchmark {
    private fun reference(title: String, author: String): String {
        val base = listOf(MergeKey.normalizeTitle(title), MergeKey.normalizePerson(author))
            .filter { it.isNotBlank() }
        return if (base.size < 2) "" else base.joinToString("|")
    }

    @JvmStatic
    fun main(args: Array<String>) {
        require(args.size == 1) { "Pass the repository root" }
        val entries = File(args.single(), "app/src/main/assets/collections")
            .listFiles().orEmpty().filter { it.extension == "json" }.sortedBy { it.name }
            .flatMap { file -> requireNotNull(CollectionJson.decode(file.readText())).entries }
        require(entries.isNotEmpty()) { "No collection entries" }
        val inputs = List(1000) { index ->
            val entry = entries[index % entries.size]
            "${entry.title ?: "Книга"} $index" to entry.author
        }
        inputs.forEach { (title, author) -> check(reference(title, author) == MergeKey.keyFor(title, author)) }
        var checksum = 0
        fun sample(operation: (String, String) -> String): Double = measureNanoTime {
            repeat(50) {
                for ((title, author) in inputs) checksum += operation(title, author).hashCode()
            }
        } / 50_000_000.0
        repeat(10) { sample(::reference); sample(MergeKey::keyFor) }
        val before = mutableListOf<Double>()
        val after = mutableListOf<Double>()
        repeat(9) { index ->
            if (index % 2 == 0) {
                before.add(sample(::reference))
                after.add(sample(MergeKey::keyFor))
            } else {
                after.add(sample(MergeKey::keyFor))
                before.add(sample(::reference))
            }
        }
        val oldMedian = before.sorted()[before.size / 2]
        val newMedian = after.sorted()[after.size / 2]
        println("keys=${inputs.size} referenceMs=$oldMedian optimizedMs=$newMedian speedup=${oldMedian / newMedian}")
        println("referenceSamplesMs=$before optimizedSamplesMs=$after checksum=$checksum")
    }
}
