package com.slukhayka.audiobooks.ui.icons

import java.io.File

/**
 * #1772 (unslop wave 1) — the scanner behind [IconSizeTokenGuardTest].
 *
 * The audit counted 69 literal icon sizes across 30 UI files against 13 uses of
 * `PaperInkIconSizes`. The direction has ONE scale (Inline 20 · Chrome 22 ·
 * Navigation 23 · Header 24 · Transport 28 · Play 30); a literal `18.dp` next to
 * it is how icon rhythm drifts, one call site at a time.
 *
 * This object answers two questions about a UI source tree: which
 * `Icon(...)` / `PaperInkIcon(...)` calls size their glyph with a literal `dp`
 * value (named `size = …`, `Modifier.size(…)`, or a width/height sizing
 * modifier), and how many such call sites each file has. The guard spends those
 * counts as a per-file budget.
 *
 * Deliberately NOT a Kotlin parser: it locates the call, walks its balanced
 * parentheses, finds each `size = …` / `.size(…)` / `.width(…)` / `.height(…)`
 * sizing expression, and looks for a dp literal or an `x.dp` conversion inside
 * that expression. A whole expression is inspected, so `if (paperInk) 18.dp
 * else 24.dp` is visible; non-sizing modifiers such as `padding(14.dp)` are not.
 * The named limit is resolution: a size passed as a named `Dp` value, through a
 * helper function or a non-icon token object cannot be followed by this scan.
 */
internal object IconSizeGuard {

    /** One literal-sized icon call site. */
    data class Offender(val file: String, val call: String, val literal: String)

    private val CALL = Regex("""\b(PaperInkIcon|Icon)\s*\(""")
    private val SIZE_START = Regex(
        """(?:\bsize\s*=\s*|\.\s*(?:size|width|height|requiredSize|requiredWidth|requiredHeight)\s*\()"""
    )
    private val DP_LITERAL = Regex("""\b\d+(?:\.\d+)?\.dp\b""")
    private val DP_CONVERSION = Regex("""\b[A-Za-z_]\w*\s*\.dp\b""")

    /** Scans the UI source tree rooted at [sourceRoot] (…/com/slukhayka/audiobooks). */
    fun offenders(sourceRoot: File): List<Offender> {
        val ui = sourceRoot.resolve("ui")
        if (!ui.isDirectory) error("UI source root not found: $ui")
        return ui.walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .sortedBy { it.path }
            .flatMap { file -> offendersIn(file, sourceRoot) }
            .toList()
    }

    /** How many literal-sized icon call sites each file has, files with none omitted. */
    fun offendersByFile(sourceRoot: File): Map<String, Int> =
        offenders(sourceRoot).groupingBy { it.file }.eachCount()

    /** The literal-sized icon call sites of one file. */
    fun offendersIn(file: File, sourceRoot: File): List<Offender> {
        val code = maskNonCode(file.readText())
        val relative = file.relativeTo(sourceRoot).invariantSeparatorsPath
        return calls(code).mapNotNull { (call, argumentText) ->
            val literal = offendingSize(argumentText) ?: return@mapNotNull null
            Offender(relative, call, literal)
        }
    }

    /**
     * The first sizing expression in one icon call that names a dp literal or an
     * `x.dp` conversion, or null when every sizing expression uses a token.
     */
    private fun offendingSize(argumentText: String): String? {
        var from = 0
        while (from < argumentText.length) {
            val start = SIZE_START.find(argumentText, from) ?: return null
            val named = start.value.contains('=')
            val open = start.range.last
            val (snippet, end) = if (named) {
                val end = namedExpressionEnd(argumentText, open + 1)
                argumentText.substring(open + 1, end).trim() to end
            } else {
                val close = matchingClose(argumentText, open)
                argumentText.substring(open + 1, close).trim() to close
            }
            if (DP_LITERAL.containsMatchIn(snippet) || DP_CONVERSION.containsMatchIn(snippet)) {
                return snippet
            }
            from = end + 1
        }
        return null
    }

    /** End of a named `size = expression` argument: the first top-level comma. */
    private fun namedExpressionEnd(text: String, start: Int): Int {
        var depth = 0
        var index = start
        while (index < text.length) {
            when (text[index]) {
                '(', '{', '[' -> depth++
                ')', '}', ']' -> {
                    if (depth == 0) return index
                    depth--
                }
                ',' -> if (depth == 0) return index
            }
            index++
        }
        return text.length
    }

    /** The closing parenthesis matching [open] in balanced [text]. */
    private fun matchingClose(text: String, open: Int): Int {
        var depth = 0
        var index = open
        while (index < text.length) {
            when (text[index]) {
                '(', '{', '[' -> depth++
                ')', '}', ']' -> {
                    depth--
                    if (depth == 0) return index
                }
            }
            index++
        }
        return text.length
    }

    /** Pairs each icon call with its balanced argument text. */
    private fun calls(code: String): List<Pair<String, String>> = buildList {
        var from = 0
        while (true) {
            val match = CALL.find(code, from) ?: return@buildList
            val open = match.range.last
            var depth = 0
            var index = open
            while (index < code.length) {
                when (code[index]) {
                    '(', '{', '[' -> depth++
                    ')', '}', ']' -> {
                        depth--
                        if (depth == 0) break
                    }
                }
                index++
            }
            if (depth != 0) return@buildList
            add(match.groupValues[1] to code.substring(open + 1, index))
            from = index + 1
        }
    }

    /**
     * Blanks comments and string/char literal CONTENTS — none of them is a call
     * site: a commented-out `Icon(…, size = 18.dp)`, or a raw `"""…"""` JS
     * snippet that happens to contain `Icon(`, must both be ignored.
     *
     * Three rules keep this honest:
     * - every character of the source maps to exactly one output character, so
     *   offsets stay valid;
     * - NEWLINES are never blanked, so line numbers do not move;
     * - raw strings (`"""…"""`) are handled explicitly. Without that the mask
     *   inverts on a file whose raw string contains a `"`: the quote would be
     *   read as the end of a normal string and the rest of the snippet would be
     *   scanned as code, and vice versa. One of the app's own UI files
     *   (`ui/screens/WebSourceBrowserScreen.kt`) carries JS in raw strings, so
     *   this is not hypothetical.
     */
    private fun maskNonCode(source: String): String {
        val out = StringBuilder(source)
        var i = 0
        while (i < source.length) {
            when {
                source.startsWith("\"\"\"", i) -> {
                    i += 3
                    while (i < source.length) {
                        if (source.startsWith("\"\"\"", i)) {
                            i += 3
                            break
                        }
                        if (source[i] != '\n') out.setCharAt(i, ' ')
                        i++
                    }
                }
                source[i] == '"' || source[i] == '\'' -> {
                    val quote = source[i]
                    i++
                    while (i < source.length) {
                        if (source[i] == '\\') {
                            out.setCharAt(i, ' ')
                            if (i + 1 < source.length) {
                                if (source[i + 1] != '\n') out.setCharAt(i + 1, ' ')
                                i += 2
                            } else {
                                i++
                            }
                            continue
                        }
                        if (source[i] == quote) {
                            i++
                            break
                        }
                        if (source[i] != '\n') out.setCharAt(i, ' ')
                        i++
                    }
                }
                source[i] == '/' && i + 1 < source.length && source[i + 1] == '/' -> {
                    while (i < source.length && source[i] != '\n') {
                        out.setCharAt(i, ' ')
                        i++
                    }
                }
                source[i] == '/' && i + 1 < source.length && source[i + 1] == '*' -> {
                    out.setCharAt(i, ' ')
                    out.setCharAt(i + 1, ' ')
                    i += 2
                    while (i < source.length) {
                        if (source[i] == '*' && i + 1 < source.length && source[i + 1] == '/') {
                            out.setCharAt(i, ' ')
                            out.setCharAt(i + 1, ' ')
                            i += 2
                            break
                        }
                        if (source[i] != '\n') out.setCharAt(i, ' ')
                        i++
                    }
                }
                else -> i++
            }
        }
        return out.toString()
    }
}
