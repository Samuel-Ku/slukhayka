package com.slukhayka.audiobooks.testing

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * #1773 AC-5 — no emoji as an icon, symbol or decoration on a shipped Android
 * surface. The Огляд «Мова» chip was the last one (a 🇺🇦/🇬🇧 flag, 🌐 for
 * «Усі»); a new screen must not quietly add the next one.
 *
 * Scope is the SHIPPED Android UI, and only that:
 *  - the `strings*.xml` files under any `res/values*` directory, and
 *  - Kotlin sources under the `ui` package tree
 *    (`app/src/main/java/com/slukhayka/audiobooks/ui/`).
 *
 * Comments are not scanned. A comment that mentions ⚙️ or ✕ is documentation,
 * not a painted glyph — [stripComments] removes them while keeping every string
 * literal, so an emoji inside `Text("…")` is still caught.
 *
 * Two exceptions are named, not assumed:
 *  - `PlayerDebugOverlay.kt` — the debug overlay, which only debug builds show;
 *  - the `data/` tree — title normalisers and catalog parsers (`CatalogParser`,
 *    `ChitakaAdapter`, `TitleNormalizer`) REMOVE emoji from book titles; they are
 *    scrubbing input, not rendering UI, and they are outside this scan by path.
 *
 * The witnesses below are the point of the guard: [stripComments] is proven to
 * keep a literal emoji and drop a commented one, and the debug exception is
 * proven load-bearing (that file still contains an emoji). A guard that cannot
 * fail is worse than none.
 */
class NoEmojiGuardTest {

    @Test
    fun `no shipped Android string resource or UI literal renders an emoji`() {
        val offenders = scanShippedUi()

        assertTrue(
            buildString {
                appendLine("emoji appears on a shipped Android surface (#1773 AC-5):")
                offenders.forEach { appendLine("  $it") }
                appendLine()
                appendLine("Draw the icon from the `PaperInkIcons` family instead. A comment")
                appendLine("that only MENTIONS a glyph is fine — this scan ignores comments.")
            },
            offenders.isEmpty()
        )
    }

    @Test
    fun `the scanner keeps a literal emoji and drops a commented one`() {
        // A comment is documentation; a literal is a painted glyph. The same
        // character must be ignored in one and reported in the other.
        val source = buildString {
            appendLine("// ⚙️ the settings destination")
            appendLine("val hint = \"🎧 Listen\"")
        }
        assertEquals(listOf(0x1F3A7), findEmoji(stripComments(source)))
    }

    @Test
    fun `a commented glyph alone is not an offender`() {
        val source = buildString {
            appendLine("/* 🌐 a globe in prose */")
            appendLine("val label = \"All\" // 🔍 not rendered")
        }
        assertTrue(findEmoji(stripComments(source)).isEmpty())
    }

    @Test
    fun `the player debug overlay is the one named exception and still contains an emoji`() {
        val overlay = File(uiRoot(), "components/PlayerDebugOverlay.kt")
        assertTrue("the named debug-overlay exception no longer exists: $overlay", overlay.isFile)
        assertTrue(
            "the debug-overlay exclusion is no longer load-bearing — either the overlay " +
                "lost its emoji (remove the exception) or this guard scans the wrong tree",
            findEmoji(stripComments(overlay.readText())).isNotEmpty()
        )
    }

    private fun scanShippedUi(): List<String> {
        val offenders = mutableListOf<String>()

        uiRoot().walkTopDown()
            .filter { it.isFile && it.extension == "kt" && it.name !in EXCLUDED_FILE_NAMES }
            .forEach { file ->
                record(file, findEmoji(stripComments(file.readText())), offenders)
            }

        resRoot().walkTopDown()
            .filter {
                it.isFile &&
                    it.parentFile?.name?.startsWith("values") == true &&
                    it.name.startsWith("strings") &&
                    it.extension == "xml"
            }
            .forEach { file ->
                val withoutComments = file.readText().replace(XML_COMMENT, "")
                record(file, findEmoji(withoutComments), offenders)
            }

        return offenders
    }

    private fun record(file: File, codePoints: List<Int>, into: MutableList<String>) {
        if (codePoints.isEmpty()) return
        val path = file.relativeTo(repoRoot()).invariantSeparatorsPath
        into += "$path: ${codePoints.distinct().joinToString { "U+%04X".format(it) }}"
    }

    /**
     * Removes line/block comments while preserving string and character literal
     * contents. Kotlin strings may carry the markers of both comment forms; a
     * plain regex would cut them, so this walks the source with an explicit
     * state.
     */
    private fun stripComments(source: String): String {
        val out = StringBuilder(source.length)
        var i = 0
        var state = CODE
        while (i < source.length) {
            val c = source[i]
            when (state) {
                CODE -> when {
                    c == '/' && i + 1 < source.length && source[i + 1] == '/' -> {
                        state = LINE_COMMENT
                        i += 2
                    }
                    c == '/' && i + 1 < source.length && source[i + 1] == '*' -> {
                        state = BLOCK_COMMENT
                        i += 2
                    }
                    source.startsWith("\"\"\"", i) -> {
                        out.append("\"\"\"")
                        i += 3
                        state = RAW_STRING
                    }
                    c == '"' -> {
                        out.append(c)
                        i++
                        state = STRING
                    }
                    c == '\'' -> {
                        out.append(c)
                        i++
                        state = CHAR
                    }
                    else -> {
                        out.append(c)
                        i++
                    }
                }
                LINE_COMMENT -> {
                    if (c == '\n') {
                        out.append(c)
                        state = CODE
                    }
                    i++
                }
                BLOCK_COMMENT -> {
                    if (c == '*' && i + 1 < source.length && source[i + 1] == '/') {
                        state = CODE
                        i += 2
                    } else {
                        i++
                    }
                }
                STRING -> {
                    out.append(c)
                    if (c == '\\' && i + 1 < source.length) {
                        out.append(source[i + 1])
                        i += 2
                    } else {
                        if (c == '"') state = CODE
                        i++
                    }
                }
                RAW_STRING -> {
                    if (source.startsWith("\"\"\"", i)) {
                        out.append("\"\"\"")
                        i += 3
                        state = CODE
                    } else {
                        out.append(c)
                        i++
                    }
                }
                CHAR -> {
                    out.append(c)
                    if (c == '\\' && i + 1 < source.length) {
                        out.append(source[i + 1])
                        i += 2
                    } else {
                        if (c == '\'') state = CODE
                        i++
                    }
                }
                else -> error("unknown scanner state $state")
            }
        }
        return out.toString()
    }

    private fun findEmoji(text: String): List<Int> =
        text.codePoints().toArray().filter(::isEmoji)

    /**
     * The pictographic ranges a reader would call "an emoji". Deliberately
     * conservative: a letter, a digit, an arrow or a Cyrillic character is not
     * one, while a star/diamond/gear/flag glyph is.
     */
    private fun isEmoji(cp: Int): Boolean =
        cp in 0x1F000..0x1FAFF || // pictographs, emoticons, transport, flags
            cp in 0x2600..0x27BF || // misc symbols + dingbats (★ ⚙ ⚠ ✕)
            cp in 0x2B00..0x2BFF || // misc symbols and arrows
            cp == 0xFE0F || // emoji presentation selector
            cp == 0x200D // zero-width joiner (compound emoji)

    private fun uiRoot(): File = resolve(
        "src/main/java/com/slukhayka/audiobooks/ui",
        "app/src/main/java/com/slukhayka/audiobooks/ui"
    )

    private fun resRoot(): File = resolve("src/main/res", "app/src/main/res")

    private fun repoRoot(): File {
        val workingDir = File(System.getProperty("user.dir"))
        return if (workingDir.name == "app") workingDir.parentFile else workingDir
    }

    private fun resolve(vararg candidates: String): File {
        // Gradle runs unit tests with cwd = app/; the fallbacks cover a
        // repository-root runner.
        val workingDir = File(System.getProperty("user.dir"))
        return candidates
            .map { File(workingDir, it) }
            .firstOrNull { it.isDirectory }
            ?: error("not found from ${workingDir.absolutePath}: ${candidates.joinToString()}")
    }

    private companion object {
        const val CODE = 0
        const val LINE_COMMENT = 1
        const val BLOCK_COMMENT = 2
        const val STRING = 3
        const val RAW_STRING = 4
        const val CHAR = 5

        /** The debug overlay the spec names as an intentional exception. */
        val EXCLUDED_FILE_NAMES = setOf("PlayerDebugOverlay.kt")

        val XML_COMMENT = Regex("(?s)<!--.*?-->")
    }
}
