package com.slukhayka.audiobooks.ui.icons

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * #1772 (unslop wave 1) — no NEW literal icon size may appear in the UI layer.
 *
 * The audit counted 69 literal sizes across 30 UI files while the direction's
 * scale (`PaperInkIconSizes`: Inline 20 · Chrome 22 · Navigation 23 · Header 24
 * · Transport 28 · Play 30) was used 13 times. A rule that is only written down
 * drifts back within a sprint, so this test pins the current set and makes it
 * shrink-only:
 *
 * - a file with MORE literal-sized `Icon(...)`/`PaperInkIcon(...)` call sites
 *   than it has today fails the build;
 * - a file with FEWER fails too, so the migration tickets (#1776 «Слухати» +
 *   «Медіатека», #1778 the rest) must lower the number instead of leaving a
 *   stale allowance behind.
 *
 * **Named limit.** The allowance is per FILE, not per line, because the same
 * files are edited by every migration ticket and by unrelated UI work: a
 * line-keyed list would go stale on a rebase and turn a moved line into a
 * failure.
 *
 * #1778 (batch B + contract) closed the debt: every production UI file now
 * names a [PaperInkIconSizes] role, so [ALLOWANCE] is empty and any literal at
 * any call site fails. The map remains as the mechanism's only documented
 * escape hatch; `literal icon sizes match the remaining allowance by file` and
 * `the allowance is empty` are the two tests a re-added entry has to get past.
 */
class IconSizeTokenGuardTest {

    private val sourceRoot: File by lazy {
        // Gradle runs unit tests with cwd = app/.
        val candidates = listOf(
            File(System.getProperty("user.dir"), "src/main/java/com/slukhayka/audiobooks"),
            File(System.getProperty("user.dir"), "app/src/main/java/com/slukhayka/audiobooks"),
        )
        candidates.firstOrNull { it.isDirectory }
            ?: error("source root not found from ${System.getProperty("user.dir")}")
    }

    @Test
    fun `literal icon sizes match the remaining allowance by file`() {
        assertEquals(ALLOWANCE, IconSizeGuard.offendersByFile(sourceRoot))
    }

    @Test
    fun `the allowance is empty — every production icon names a role`() {
        assertTrue(
            "The debt #1772 opened and #1776/#1778 paid off is closed: a production " +
                "UI file may not carry a literal-size budget at all. A re-added entry " +
                "is visible here and in the stale-budget test. Present: " +
                ALLOWANCE.entries.joinToString { (file, allowed) -> "$file: $allowed" },
            ALLOWANCE.isEmpty()
        )
    }

    @Test
    fun `the scanner sees a literal call and ignores comments, strings and tokens`() {
        // A raw string cannot be nested inside a raw string, so the fixture is
        // built line by line: the point is the CONTENT the scanner reads.
        val fixture = buildString {
            appendLine("package fixture")
            appendLine()
            appendLine("// Icon(Heart, null, Modifier.size(18.dp)) — a comment, not a call site")
            appendLine("val documented = " + '"' + "Icon(x, size = 16.dp)" + '"')
            appendLine("val js = " + TRIPLE)
            appendLine("  function draw() { return " + '"' + "Icon(y, size = 42.dp)" + '"' + " }")
            appendLine("  // Icon(z, size = 17.dp)")
            appendLine(TRIPLE)
            appendLine()
            appendLine("fun token() {")
            appendLine("    Icon(icon = Heart, contentDescription = null, modifier = Modifier.size(PaperInkIconSizes.Inline))")
            appendLine("}")
            appendLine()
            appendLine("fun literal() {")
            appendLine("    Icon(icon = Heart, contentDescription = null, modifier = Modifier.size(19.dp))")
            appendLine("}")
            appendLine()
            appendLine("fun afterRawString() {")
            appendLine("    PaperInkIcon(icon = Heart, contentDescription = null, size = 21.dp)")
            appendLine("}")
        }
        val file = File.createTempFile("icon-size-guard", ".kt")
        try {
            file.writeText(fixture)
            val found = IconSizeGuard.offendersIn(file, file.parentFile)
            assertEquals(
                "only real call sites count — not comments, not normal strings, not raw strings, " +
                    "and code AFTER a raw string must still be seen: " +
                    found.joinToString { "${it.call} ${it.literal}" },
                listOf("19", "21"),
                found.map { it.literal.filter(Char::isDigit) }.sorted()
            )
        } finally {
            file.delete()
        }
    }

    @Test
    fun `the scanner catches conditions, width-only modifiers and Int-to-dp conversions`() {
        val fixture = buildString {
            appendLine("package fixture")
            appendLine()
            appendLine("fun conditional() {")
            appendLine("    Icon(heart, null, Modifier.size(if (paperInk) 18.dp else 24.dp))")
            appendLine("}")
            appendLine()
            appendLine("fun namedConditional() {")
            appendLine("    PaperInkIcon(heart, null, size = if (compact) 12.dp else 14.dp)")
            appendLine("}")
            appendLine()
            appendLine("fun widthOnly() {")
            appendLine("    Icon(globe, null, Modifier.width(24.dp))")
            appendLine("}")
            appendLine()
            appendLine("fun convertedInt(size: Int) {")
            appendLine("    Icon(star, null, modifier = Modifier.size(size.dp))")
            appendLine("}")
            appendLine()
            appendLine("fun tokensAndPadding() {")
            appendLine("    Icon(globe, null, Modifier.padding(14.dp).size(PaperInkIconSizes.Chrome))")
            appendLine("    Icon(heart, null, Modifier.size(if (paperInk) PaperInkIconSizes.CompactAction else PaperInkIconSizes.Header))")
            appendLine("    PaperInkIcon(heart, null, size = if (compact) PaperInkIconSizes.DismissBadge else PaperInkIconSizes.Meta)")
            appendLine("}")
        }
        val file = File.createTempFile("icon-size-guard-forms", ".kt")
        try {
            file.writeText(fixture)
            val found = IconSizeGuard.offendersIn(file, file.parentFile)
            assertEquals(
                "conditions, width-only modifiers and Int-to-dp converts are the uncovered " +
                    "forms; padding and token branches must not be flagged: " +
                    found.joinToString { it.literal },
                listOf(
                    "if (paperInk) 18.dp else 24.dp",
                    "if (compact) 12.dp else 14.dp",
                    "24.dp",
                    "size.dp",
                ).sorted(),
                found.map { it.literal }.sorted()
            )
        } finally {
            file.delete()
        }
    }

    private companion object {

        /** Kotlin's raw-string delimiter, kept out of the fixture literal. */
        const val TRIPLE = "\"\"\""

        /**
         * Literal-sized icon call sites per file when the guard was introduced
         * (69 across 30 files). #1776 migrated «Слухати» й «Медіатека»;
         * #1778 migrated the remaining surfaces and left this map empty, so
         * every production UI file has a budget of 0. Nothing raises a number,
         * and `the allowance is empty` makes a re-added entry fail.
         */
        val ALLOWANCE: Map<String, Int> = emptyMap()
    }
}
