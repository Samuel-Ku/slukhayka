package com.slukhayka.audiobooks.testing

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * #1389 — check every referenced string and plural across the app. AppLocaleTest
 * protects the Polish language switch independently.
 *
 * Language names are the one deliberate exception: «Українська» and «English»
 * are endonyms shown as-is on the interface-language screen, so they are
 * excluded from the "no Cyrillic" check by name rather than by weakening the rule.
 */
class PolishCoverageGuardTest {

    private val appRoot: File by lazy {
        listOf(File(System.getProperty("user.dir")), File(System.getProperty("user.dir"), "app"))
            .firstOrNull { File(it, "src/main/res").isDirectory }
            ?: error("app root not found from ${System.getProperty("user.dir")}")
    }

    private val res: File get() = File(appRoot, "src/main/res")

    /** Every string key the application source can reach. */
    private val referenced: Map<String, String> by lazy {
        val reference = Regex("""R\.(string|plurals|array)\.([a-z0-9_]+)""")
        val found = LinkedHashMap<String, String>()
        File(appRoot, "src/main/java").walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .forEach { source ->
                reference.findAll(source.readText(charset = Charsets.UTF_8)).forEach { match ->
                    check(match.groupValues[1] != "array") {
                        "Add array coverage for ${match.value} in ${source.name}"
                    }
                    found.putIfAbsent(match.groupValues[2], match.groupValues[1])
                }
            }
        assertTrue(
            "the source walk produced ${found.size} keys — a green run here would prove nothing",
            found.size >= 900
        )
        found
    }

    private fun valuesIn(directory: File): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        val stringNode = Regex("""<string\s+name="([^"]+)"[^>]*>(.*?)</string>""", RegexOption.DOT_MATCHES_ALL)
        val pluralNode = Regex("""<plurals\s+name="([^"]+)"[^>]*>(.*?)</plurals>""", RegexOption.DOT_MATCHES_ALL)
        (directory.listFiles() ?: emptyArray())
            .filter { it.isFile && it.name.endsWith(".xml") }
            .sortedBy { it.name }
            .forEach { file ->
                val text = file.readText(charset = Charsets.UTF_8)
                stringNode.findAll(text).forEach { out[it.groupValues[1]] = it.groupValues[2] }
                pluralNode.findAll(text).forEach { out[it.groupValues[1]] = it.groupValues[2] }
            }
        return out
    }

    private val ukrainian: Map<String, String> by lazy { valuesIn(res.resolve("values")) }
    private val polish: Map<String, String> by lazy { valuesIn(res.resolve("values-pl")) }

    /** Endonyms deliberately rendered in their own script on the language screen. */
    private val endonyms = setOf("app_locale_ukrainian", "content_language_uk")

    private val cyrillic = Regex("[А-Яа-яІіЇїЄєҐґ]")
    private val placeholder = Regex("""%(?:\d+\$)?[sd]|%%""")
    private val quantityItem = Regex("""<item\s+quantity="([a-z]+)"[^>]*>(.*?)</item>""", RegexOption.DOT_MATCHES_ALL)

    private fun quantitiesOf(raw: String): Map<String, List<String>> =
        quantityItem.findAll(raw).associate { match ->
            match.groupValues[1] to placeholder.findAll(match.groupValues[2]).map { it.value }.sorted().toList()
        }

    @Test
    fun `every line the app can reach has a polish value`() {
        val missing = referenced.keys.filterNot { polish.containsKey(it) }.sorted()
        assertTrue(
            "these lines are reachable but absent from `values-pl`, so a Polish device falls " +
                "back to Ukrainian:\n  " + missing.joinToString("\n  "),
            missing.isEmpty()
        )
    }

    @Test
    fun `no reachable line in the polish set is a ukrainian copy`() {
        val copies = referenced.keys.mapNotNull { key ->
            val value = polish[key] ?: return@mapNotNull null
            if (key in endonyms) null else if (cyrillic.containsMatchIn(value)) key else null
        }.sorted()
        assertTrue(
            "these `values-pl` lines still carry Cyrillic letters — copied from `values/` " +
                "instead of translated, the #1385 mixture:\n  " + copies.joinToString("\n  "),
            copies.isEmpty()
        )
    }

    @Test
    fun `placeholders in the polish set match the ukrainian source`() {
        val offenders = referenced.keys.mapNotNull { key ->
            val ukrainianText = ukrainian[key] ?: return@mapNotNull "$key: no Ukrainian source"
            val polishText = polish[key] ?: return@mapNotNull null
            val ukrainianQuantities = quantitiesOf(ukrainianText)
            val polishQuantities = quantitiesOf(polishText)
            if (ukrainianQuantities.isEmpty() && polishQuantities.isEmpty()) {
                val expected = placeholder.findAll(ukrainianText).map { it.value }.sorted().toList()
                val actual = placeholder.findAll(polishText).map { it.value }.sorted().toList()
                return@mapNotNull if (expected == actual) null else "$key: expected $expected, found $actual"
            }
            val fallback = ukrainianQuantities["other"]
            val diff = polishQuantities.mapNotNull { (quantity, actual) ->
                val expected = ukrainianQuantities[quantity] ?: fallback
                    ?: return@mapNotNull "$key/$quantity: no Ukrainian quantity to compare"
                if (expected == actual) null else "$key/$quantity: expected $expected, found $actual"
            }
            if (diff.isEmpty()) null else diff.joinToString("; ")
        }.sorted()
        assertTrue(
            "placeholders differ from the Ukrainian source, so `String.format` could throw on a " +
                "Polish device:\n  " + offenders.joinToString("\n  "),
            offenders.isEmpty()
        )
    }

    @Test
    fun `Polish plurals include every required category`() {
        val incomplete = polish.filterValues { it.contains("<item quantity=") }.mapNotNull { (name, raw) ->
            val categories = quantitiesOf(raw).keys
            if (categories.containsAll(listOf("one", "few", "many", "other"))) null
            else "$name: ${categories.sorted()}"
        }.sorted()
        assertTrue(
            "these Polish plurals miss a category Polish requires:\n  " +
                incomplete.joinToString("\n  "),
            incomplete.isEmpty()
        )
    }
}
