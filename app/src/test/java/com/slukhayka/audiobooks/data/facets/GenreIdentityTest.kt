package com.slukhayka.audiobooks.data.facets

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.MessageDigest

class GenreIdentityTest {
    @Test
    fun `bounded ids keep stored genre and shared assertion keys`() {
        assertEquals("genre-d0cd9d095bbe02a9", FacetIdentity.boundedId("genre", "жахи"))
        assertEquals(
            "shared-genre-75e50f20b836f6dc",
            FacetIdentity.boundedId("shared-genre", "4read-work-0123456789abcdef01234567-0|detective")
        )
    }

    @Test
    fun `bounded ids match the original formatter across UTF-8 inputs`() {
        for (text in listOf("", "fantasy", "леся українка", "і\u0308", "📚", "а".repeat(1024))) {
            val legacy = MessageDigest.getInstance("SHA-256")
                .digest(text.toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it) }
                .take(16)
            assertEquals("author-$legacy", FacetIdentity.boundedId("author", text))
        }
    }

    @Test
    fun `known Ukrainian variants share one stable identity`() {
        val facets = GenreIdentity.fromSourceText(
            "  ФАНТАСТИКА · Наукова   фантастика, sci-fi / Фентезі / фентезі  "
        )

        assertEquals(
            listOf(
                NormalizedGenre("science-fiction", "Фантастика"),
                NormalizedGenre("fantasy", "Фентезі")
            ),
            facets
        )
    }

    @Test
    fun `fantasy translations share one facet and leave science fiction separate`() {
        val fantasy = NormalizedGenre("fantasy", "Фентезі")
        for (raw in listOf("Фентезі", "Фантазія", "Fantasy", "  FANTASY  ")) {
            assertEquals(raw, listOf(fantasy), GenreIdentity.fromSourceText(raw))
        }
        assertEquals(
            listOf(fantasy, NormalizedGenre("science-fiction", "Фантастика")),
            GenreIdentity.fromSourceText("Fantasy / Фантазія / Фентезі / Наукова фантастика")
        )
        val stored = GenreIdentity.claimIdentities("Fantasy").single()
        assertEquals(fantasy, stored.genre)
        assertEquals(FacetIdentity.boundedId("genre", "fantasy"), stored.priorHashedId)
    }

    @Test
    fun `blank claims stay unknown and unknown identities are bounded deterministic`() {
        assertTrue(GenreIdentity.fromSourceText("  · , /  ").isEmpty())
        assertTrue(GenreIdentity.fromSourceText("4read Каталог").isEmpty())
        assertTrue(GenreIdentity.fromSourceText("Каталог").isEmpty())

        val first = GenreIdentity.fromSourceText("  Химерна   проза  ").single()
        val repeated = GenreIdentity.fromSourceText("химерна проза").single()
        val other = GenreIdentity.fromSourceText("Воєнна проза").single()

        assertEquals(first, repeated)
        assertEquals("Химерна проза", first.label)
        assertTrue(first.id.length <= 40)
        assertNotEquals(first.id, other.id)
    }

    /**
     * #702 (T4) — the shelves the sources really claim get ONE shared identity.
     *
     * Every wording below is observed in a captured page: 4read's menu and book
     * pages (`4read-book-7589-2026-09-03.html`), sound-books' categories and
     * lihtar's library. «Дитячі» and «Дитяча література» are the same shelf, so
     * they land on one id — the point of a dictionary.
     */
    @Test
    fun `genres the sources claim share one identity across their wordings`() {
        assertEquals(
            listOf(
                NormalizedGenre("horror", "Жахи"),
                NormalizedGenre("adventure", "Пригоди"),
                NormalizedGenre("biography", "Біографії"),
                NormalizedGenre("self-development", "Саморозвиток"),
                NormalizedGenre("historical-prose", "Історична проза"),
                NormalizedGenre("childrens-literature", "Дитяча література"),
                NormalizedGenre("romance", "Любовні романи")
            ),
            GenreIdentity.fromSourceText(
                "Жахи / Пригоди / Біографії / Саморозвиток / Історична проза / Дитячі / Любовні романи"
            )
        )
        assertEquals(
            "два написання однієї полиці — один id",
            GenreIdentity.fromSourceText("дитячі"),
            GenreIdentity.fromSourceText("Дитяча література")
        )
    }

    /**
     * #1053 — «Попаданці»: одна полиця, одне написання, один id.
     *
     * Заява спостережена на chitaka.com.ua: жанровий індекс `/zhanryi/` несе
     * `title="Попаданці"` на `/zhanryi/fantastika/popadancy/`, і сторінка
     * полиці називає «Попаданці» у власному `<title>` та `<h1>` (захоплено
     * 2026-10-10). 4read має те саме слово як теґ — окремий регістр, те саме
     * написання. Регістр і пробіли не роблять з нього другу полицю, тож усі
     * рядки нижче мусять упасти на `portal-fantasy`.
     */
    @Test
    fun `the portal fantasy shelf a source claims keeps one identity across its spellings`() {
        val observed = listOf(
            "Попаданці",          // chitaka, жанровий індекс і сторінка полиці
            "попаданці",          // 4read, теґ
            "  ПОПАДАНЦІ ",       // той самий текст у іншому регістрі
            "Попаданці · попаданці"
        )

        for (raw in observed) {
            assertEquals(
                "написання «$raw» мусить упасти на portal-fantasy",
                listOf(NormalizedGenre("portal-fantasy", "Попаданці")),
                GenreIdentity.fromSourceText(raw)
            )
        }
        assertEquals(
            NormalizedGenre("portal-fantasy", "Попаданці"),
            GenreIdentity.canonicalIdentities["portal-fantasy"]
        )
        // Реальна форма заяви chitaka: полиця вкладена ПІД Фантастику, а
        // трейл джерела склеюється в один рядок (SourceCatalog.kt:1576) —
        // обидві полиці мусять вижити окремо, жодного злиття в один facet.
        assertEquals(
            listOf(
                NormalizedGenre("science-fiction", "Фантастика"),
                NormalizedGenre("portal-fantasy", "Попаданці")
            ),
            GenreIdentity.fromSourceText("Фантастика · Попаданці")
        )
    }

    /**
     * Межа тієї самої заяви. Джерело заявляє не лише назву полиці: 4read має
     * теґ «попаданці в інші світи» (захоплено 2026-10-10). Це довший текст, а
     * не інше написання тієї самої назви, тож він лишається ПОХІДНИМ — як і
     * будь-який невідомий текст, хешований id (ADR-0014, #1053). Злити його в
     * `portal-fantasy` означало б курувати, а не нормалізувати.
     */
    @Test
    fun `a longer tag that only mentions the shelf keeps a derived identity`() {
        val derived = GenreIdentity.fromSourceText("попаданці в інші світи").single()

        assertEquals("Попаданці в інші світи", derived.label)
        assertEquals(
            "незнайомий текст мусить лишитися хешованим",
            FacetIdentity.boundedId("genre", "попаданці в інші світи"),
            derived.id
        )
        assertTrue(
            "вигаданого канонічного id бути не має: ${derived.id}",
            derived.id !in GenreIdentity.canonicalIdentities
        )
    }

    /**
     * The honesty guard of the same change: a genre no source claims stays
     * DERIVED, never canonical. «Класика» and «нон-фікшн» are named by the
     * achievements ticket, but no captured source page claims either word, so
     * both keep a hashed identity (ADR-0014, #1053).
     */
    @Test
    fun `a genre no source claims keeps a derived identity`() {
        val unclaimed = GenreIdentity.fromSourceText("Класика / Нон-фікшн")

        assertEquals(listOf("Класика", "Нон-фікшн"), unclaimed.map { it.label })
        assertTrue(
            "вигаданого канонічного id бути не має: ${unclaimed.map { it.id }}",
            unclaimed.none { it.id in GenreIdentity.canonicalIdentities }
        )
    }

    /**
     * #702 (T4) — the migration reads a stored claim with BOTH identities: the
     * one it carries now and the hash it carried before the dictionary knew it.
     * Without the second one a row already in the library could never move.
     */
    @Test
    fun `a stored claim reports its identity now and the hash it carried before`() {
        val claims = GenreIdentity.claimIdentities("  ЖАХИ ")

        assertEquals(1, claims.size)
        assertEquals(NormalizedGenre("horror", "Жахи"), claims.single().genre)
        assertEquals(FacetIdentity.boundedId("genre", "жахи"), claims.single().priorHashedId)
        assertTrue("не-жанр не має заяви: ${GenreIdentity.claimIdentities("Каталог")}", GenreIdentity.claimIdentities("Каталог").isEmpty())
    }

    @Test
    fun `canonical input keeps its shared id and derives display only from raw text`() {
        assertEquals(
            NormalizedGenre("shared-genre-id", "Химерна проза"),
            GenreIdentity.fromCanonical("shared-genre-id", "  химерна   проза ")
        )
        assertEquals(
            NormalizedGenre("fantasy", "Фентезі"),
            GenreIdentity.fromCanonical("fantasy", "Фантастика / Фентезі")
        )
        assertEquals(null, GenreIdentity.fromCanonical("catalog", "Каталог"))
    }

    @Test
    fun `known shared identities keep vocabulary labels across raw translations`() {
        assertEquals(
            NormalizedGenre("fantasy", "Фентезі"),
            GenreIdentity.fromCanonical("fantasy", "Fantastique")
        )
        assertEquals(
            NormalizedGenre("portal-fantasy", "Попаданці"),
            GenreIdentity.fromCanonical("portal-fantasy", "Portal fantasy")
        )
        assertEquals(
            NormalizedGenre("shared-unlisted", "Portal fantasy"),
            GenreIdentity.fromCanonical("shared-unlisted", "Portal fantasy")
        )
        assertEquals(null, GenreIdentity.fromCanonical("fantasy", "Каталог"))
    }

    @Test
    fun `query aliases include old hashed ids without joining science fiction`() {
        val fantasyIds = GenreIdentity.queryIds(listOf("fantasy")).toSet()
        for (wording in listOf("fantasy", "фентезі", "фантазія")) {
            val oldId = FacetIdentity.boundedId("genre", wording)
            assertEquals(fantasyIds, GenreIdentity.queryIds(listOf(oldId)).toSet())
        }
        for (sharedId in listOf("фентезі", "фантазія")) {
            assertEquals(listOf(sharedId), GenreIdentity.queryIds(listOf(sharedId)))
            assertEquals(false, sharedId in fantasyIds)
            assertEquals(NormalizedGenre(sharedId, "Детективи"), GenreIdentity.fromCanonical(sharedId, "Детектив"))
        }
        assertEquals(emptyList<String>(), GenreIdentity.queryIds(emptyList()))
        assertEquals(listOf("unlisted"), GenreIdentity.queryIds(listOf("unlisted")))
        assertEquals(emptySet<String>(), fantasyIds.intersect(GenreIdentity.queryIds(listOf("science-fiction")).toSet()))
    }

    @Test
    fun `parent expansion follows captured subgenre claims without guessing Fantasy ancestry`() {
        val html = javaClass.getResource("/fixtures/chitaka-zhanryi-2026-10-10.html")!!.readText()
        assertTrue(html.contains("👽 Фантастика"))
        assertTrue(html.contains(">Піджанри</span>"))
        val children = Regex("""<a href="https://chitaka.com.ua/zhanryi/fantastika/[^" ]+/"[^>]*title="([^"]+)"""")
            .findAll(html).map { it.groupValues[1] }.toList()
        assertEquals(11, children.size)
        val parent = GenreIdentity.queryIds(listOf("science-fiction")).toSet()
        val fantasy = GenreIdentity.queryIds(listOf("fantasy")).toSet()
        children.forEach { wording ->
            val child = GenreIdentity.fromSourceText(wording).single().id
            assertTrue("source child $wording must be in parent query", child in parent)
            assertTrue("no captured child belongs to Fantasy", child !in fantasy)
        }
        assertEquals(parent, GenreIdentity.queryIds(listOf(
            FacetIdentity.boundedId("genre", "фантастика"))).toSet())
        assertTrue("a child must not include siblings or its parent",
            "science-fiction" !in GenreIdentity.queryIds(listOf("portal-fantasy")))
        assertEquals(listOf("portal-fantasy"), GenreIdentity.fromSourceText("Попаданці").map { it.id })
    }

}
