package com.slukhayka.audiobooks.testing

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * #1870 — the source-side half of the storage-surface localization.
 *
 * `Format.kt` is the ONE byte-size and destructive-copy seam of the storage
 * surface. The rendered EN/PL tests prove today's strings; this scan makes the
 * defect impossible to reintroduce: no Ukrainian string literal may return to
 * the formatter, and its units must keep coming from the locale resources.
 */
class StorageCopySourceGuardTest {

    private val source: File by lazy {
        val candidates = listOf(
            File(System.getProperty("user.dir"), "src/main/java/com/slukhayka/audiobooks/ui/library/Format.kt"),
            File(System.getProperty("user.dir"), "app/src/main/java/com/slukhayka/audiobooks/ui/library/Format.kt")
        )
        candidates.firstOrNull { it.isFile }
            ?: error("Format.kt not found from ${System.getProperty("user.dir")}")
    }

    @Test
    fun `the storage copy seam carries no hardcoded cyrillic literal`() {
        val code = source.readText()
            .replace(BLOCK_COMMENT, "")
            .replace(LINE_COMMENT, "")
        val literals = CYRILLIC_LITERAL.findAll(code).map { it.value }.toList()
        assertTrue(
            "Storage units and destructive confirmations must come from resources (#1870). " +
                "Hardcoded literals found: $literals",
            literals.isEmpty()
        )
    }

    @Test
    fun `the byte formatter reads its unit glyphs from resources`() {
        val code = source.readText()
        assertTrue(
            "formatBytes must resolve the MB unit from R.string.storage_size_mb",
            code.contains("R.string.storage_size_mb")
        )
        assertTrue(
            "formatBytes must resolve the GB unit from R.string.storage_size_gb",
            code.contains("R.string.storage_size_gb")
        )
    }

    private companion object {
        val BLOCK_COMMENT = Regex("/\\*.*?\\*/", RegexOption.DOT_MATCHES_ALL)
        val LINE_COMMENT = Regex("//[^\n]*")
        val CYRILLIC_LITERAL = Regex("\"[^\"\n]*[А-Яа-яІіЇїЄєҐґ][^\"\n]*\"")
    }
}
