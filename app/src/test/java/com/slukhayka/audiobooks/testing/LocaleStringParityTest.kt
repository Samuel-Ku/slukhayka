package com.slukhayka.audiobooks.testing

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

/**
 * slk-20261203-70f638 — automated key parity between the three supported
 * string resource locales: `values` (Ukrainian source), `values-en` and
 * `values-pl`. A locale that is missing a key silently falls back to the
 * Ukrainian copy on that surface, so the sets must stay equal; a missing key
 * in any one of them fails this test.
 */
class LocaleStringParityTest {

    private val appRoot: File by lazy {
        listOf(File(System.getProperty("user.dir")), File(System.getProperty("user.dir"), "app"))
            .firstOrNull { File(it, "src/main/res").isDirectory }
            ?: error("app root not found from ${System.getProperty("user.dir")}")
    }

    private val res: File get() = File(appRoot, "src/main/res")

    private val keyPattern = Regex("""<(string|plurals)\s+name="([^"]+)"""")

    private fun keysOf(qualifier: String): Set<String> {
        val dir = File(res, qualifier)
        val out = LinkedHashSet<String>()
        (dir.listFiles() ?: emptyArray())
            .filter { it.isFile && it.name.endsWith(".xml") }
            .forEach { file ->
                keyPattern.findAll(file.readText(charset = Charsets.UTF_8)).forEach { match ->
                    out.add(match.groupValues[2])
                }
            }
        return out
    }

    private val ukrainian: Set<String> by lazy { keysOf("values") }
    private val english: Set<String> by lazy { keysOf("values-en") }
    private val polish: Set<String> by lazy { keysOf("values-pl") }

    @Test
    fun `the guard reads a non-trivial source set`() {
        assertTrueSize(ukrainian.size)
        assertTrueSize(english.size)
        assertTrueSize(polish.size)
    }

    private fun assertTrueSize(size: Int) {
        org.junit.Assert.assertTrue(
            "a locale qualifier produced $size keys — a green run here would prove nothing",
            size >= 1300
        )
    }

    @Test
    fun `values and values-en have identical key sets`() {
        assertEquals(
            "keys present in `values` but missing from `values-en`:\n" +
                (ukrainian - english).sorted().joinToString("\n"),
            emptySet<String>(),
            ukrainian - english
        )
        assertEquals(
            "keys present in `values-en` but missing from `values`:\n" +
                (english - ukrainian).sorted().joinToString("\n"),
            emptySet<String>(),
            english - ukrainian
        )
    }

    @Test
    fun `values and values-pl have identical key sets`() {
        assertEquals(
            "keys present in `values` but missing from `values-pl`:\n" +
                (ukrainian - polish).sorted().joinToString("\n"),
            emptySet<String>(),
            ukrainian - polish
        )
        assertEquals(
            "keys present in `values-pl` but missing from `values`:\n" +
                (polish - ukrainian).sorted().joinToString("\n"),
            emptySet<String>(),
            polish - ukrainian
        )
    }

    @Test
    fun `values-en and values-pl have identical key sets`() {
        assertEquals(
            "keys present in `values-en` but missing from `values-pl`:\n" +
                (english - polish).sorted().joinToString("\n"),
            emptySet<String>(),
            english - polish
        )
        assertEquals(
            "keys present in `values-pl` but missing from `values-en`:\n" +
                (polish - english).sorted().joinToString("\n"),
            emptySet<String>(),
            polish - english
        )
    }
}