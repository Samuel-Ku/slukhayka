package com.slukhayka.audiobooks.testing

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Check this batch's source list, including unexpected array references.
 * [PolishCoverageGuardTest] covers Cyrillic text, placeholders and duplicate keys globally.
 */
class PolishLibraryBatchGuardTest {

    /** `app/` — Gradle runs unit tests with cwd = app/, other runners with cwd = repo root. */
    private val appRoot: File by lazy {
        listOf(File(System.getProperty("user.dir")), File(System.getProperty("user.dir"), "app"))
            .firstOrNull { File(it, "src/main/res").isDirectory }
            ?: error("app root not found from ${System.getProperty("user.dir")}")
    }

    private val res: File get() = File(appRoot, "src/main/res")

    /** The batch boundary: the sources that own the library / shelves / saved surfaces. */
    private val areaSources: List<File> by lazy {
        val files = listOf(
            "src/main/java/com/slukhayka/audiobooks/ui/screens/LibraryScreen.kt",
            "src/main/java/com/slukhayka/audiobooks/ui/screens/LibraryFilterSheet.kt",
            "src/main/java/com/slukhayka/audiobooks/ui/screens/LibraryImportSheet.kt",
            "src/main/java/com/slukhayka/audiobooks/ui/screens/LibraryBookGrid.kt",
            "src/main/java/com/slukhayka/audiobooks/ui/screens/CollectionsIndexScreen.kt",
            "src/main/java/com/slukhayka/audiobooks/ui/screens/PeopleScreen.kt",
            "src/main/java/com/slukhayka/audiobooks/ui/library/LibraryModel.kt",
        ).map { File(appRoot, it) }
        val collections = File(
            appRoot,
            "src/main/java/com/slukhayka/audiobooks/ui/screens/collections"
        ).walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()
        val missing = files.filterNot { it.isFile }
        assertTrue(
            "the batch area lists sources that no longer exist (the area moved, not the test): " +
                missing.joinToString { it.path },
            missing.isEmpty()
        )
        files + collections
    }

    private val reference = Regex("""R\.(string|plurals|array)\.([a-z0-9_]+)""")

    /** `key` → every value of that key in one resource qualifier, as raw XML text. */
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

    private val polish: Map<String, String> by lazy { valuesIn(res.resolve("values-pl")) }

    /** Every `R.string` / `R.plurals` the batch area names. */
    private fun area(): Map<String, String> {
        val found = LinkedHashMap<String, String>()
        areaSources.forEach { source ->
            val text = source.readText(charset = Charsets.UTF_8)
            reference.findAll(text).forEach { match ->
                val kind = match.groupValues[1]
                val key = match.groupValues[2]
                if (kind == "array") {
                    throw AssertionError(
                        "${source.name} reaches the string array `$key`; add array support to " +
                            "this guard (or keep the array out of the batch area) instead of " +
                            "letting it fall back to Ukrainian silently"
                    )
                }
                found[key] = kind
            }
        }
        assertTrue(
            "the batch area produced ${found.size} keys — the source walk found nothing, so a " +
                "green run here would prove nothing",
            found.size >= 200
        )
        return found
    }

    @Test
    fun `every line in the batch area has a polish value`() {
        val missing = area().keys.filterNot { polish.containsKey(it) }.sorted()
        assertTrue(
            "these library/shelves/saved lines are absent from `values-pl` and would fall back " +
                "to Ukrainian:\n  " + missing.joinToString("\n  "),
            missing.isEmpty()
        )
    }

}
