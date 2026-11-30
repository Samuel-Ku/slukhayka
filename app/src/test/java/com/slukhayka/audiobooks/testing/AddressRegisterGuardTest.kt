package com.slukhayka.audiobooks.testing

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * #1777 (audit U13/U14) — the Apple copy speaks to the listener in ONE
 * grammatical register, and no line plays two roles.
 *
 * Before this guard the neighbouring empty states said «Онови стрічку — або
 * заглянь у „Медіатеку“» (ти) and «Тут з'явиться ваша поточна книга, щойно ви
 * почнете слухати» (ви) inside the SAME panel, and the twin error lines existed
 * in both persons. Nothing mechanical stopped a new surface from picking either
 * register, so the rule lived only in a review.
 *
 * The target register is the plural one («ви»): the web client already speaks
 * it, the majority of the shipped lines speak it, and #1766's fresh copy landed
 * in it. Polish keeps its own natural address (singular «ty» forms are correct
 * there, so the register scan reads the Ukrainian source only); English does not
 * mark person at all.
 *
 * What this guard pins, one test per acceptance criterion:
 *
 * 1. AC-1 — no Ukrainian line uses a singular form of address. The forbidden
 *    forms are NOT a hand-written list of the six lines this ticket fixed: they
 *    are derived from the corpus itself (every plural imperative
 *    «…йте»/«…іть» in the resources generates its singular counterpart) plus the
 *    singular pronouns. A new plural line therefore protects its own singular
 *    twin without anyone remembering to add it.
 * 2. AC-2 — no empty-state title repeats the value of a line that other
 *    surfaces render as their own label (eyebrow, section or shelf caption).
 *    Reusing one title in the SAME role on several absence surfaces stays legal,
 *    which is why the role set, not the value alone, is what is compared.
 * 3. AC-3 — a one-sentence action or short label carries no trailing full stop;
 *    a multi-sentence text keeps its sentence punctuation.
 * 4. AC-4 — no exclamation mark on any interface line in any of the three
 *    locales.
 *
 * **Named limits** (read, not assumed):
 * - These are source scans of the resource XML, not of rendered Compose text: a
 *   Ukrainian literal typed straight into Kotlin is invisible here (U15 has its
 *   own guards).
 * - The register scan is a word-form scan with an explicitly derived corpus. An
 *   unknown singular verb form that has NO plural twin in the resources and is
 *   not in [EXPLICIT_SINGULAR_FORMS] would pass; the list of such forms is kept
 *   as small as the shipped copy allows, and the corpus derivation keeps every
 *   future pair covered.
 * - The role rule (AC-2) reads a named set of empty-state title keys
 *   ([EMPTY_STATE_TITLES]). A seventh absence surface added later must be listed
 *   here, exactly like #1766's guard lists its six surfaces; a wrong reuse
 *   between two unlisted keys is not caught.
 * - The trailing-dot rule reads keys whose name marks an action role, with
 *   bodies/errors/hints/statuses excluded by name. A button label named unlike
 *   an action could slip through; the rule's job is to stop the regression the
 *   ticket names, not to classify arbitrary key names.
 */
class AddressRegisterGuardTest {

    private val appRoot: File by lazy {
        val cwd = File(System.getProperty("user.dir"))
        listOf(cwd, File(cwd, "app"))
            .firstOrNull { File(it, "src/main/res").isDirectory }
            ?: error("app root not found from $cwd")
    }

    private val res: File get() = File(appRoot, "src/main/res")

    private val ukrainian: Map<String, String> by lazy { valuesIn("values") }
    private val english: Map<String, String> by lazy { valuesIn("values-en") }
    private val polish: Map<String, String> by lazy { valuesIn("values-pl") }

    // --- AC-1: one grammatical register --------------------------------------

    @Test
    fun `every українська line addresses the listener in the plural register`() {
        val forbidden = forbiddenSingularForms(ukrainian.values)
        val offenders = ukrainian.flatMap { (key, value) ->
            words(value)
                .filter { word -> word in forbidden }
                .map { word -> "$key: «${value.trim()}» uses the singular «$word»" }
        }

        assertTrue(
            "the Ukrainian interface addresses the listener in one register: the " +
                "plural («ви»). These lines speak in the singular («ти»), so one " +
                "screen reads like two different products: $offenders",
            offenders.isEmpty()
        )
    }

    @Test
    fun `the register scan is not vacuous - it reads a real corpus and its plural twin`() {
        val forbidden = forbiddenSingularForms(ukrainian.values)

        assertTrue(
            "the Ukrainian corpus is too small to prove anything: ${ukrainian.size} lines",
            ukrainian.size >= 1200
        )
        assertTrue(
            "the plural twin of «спробуйте» must be forbidden — otherwise the " +
                "derivation silently stopped working",
            "спробуй" in forbidden
        )
        assertTrue(
            "singular pronouns must be forbidden — «тебе» is the one #1777 shipped",
            "тебе" in forbidden && "твій" in forbidden
        )
    }

    // --- AC-2: one line, one role --------------------------------------------

    @Test
    fun `no empty-state title doubles as another surface's label`() {
        val offenders = listOf("uk" to ukrainian, "en" to english, "pl" to polish)
            .flatMap { (locale, values) -> titleCollisions(locale, values) }

        assertTrue(
            "an empty-state title describes an ABSENCE; an eyebrow, section or " +
                "shelf caption describes a filled surface. Sharing one phrase " +
                "makes it mean two things depending on where it renders (U14): " +
                offenders.joinToString("; "),
            offenders.isEmpty()
        )
    }

    // --- AC-3: short labels carry no full stop -------------------------------

    @Test
    fun `no one-sentence action label ends with a full stop`() {
        val offenders = listOf("uk" to ukrainian, "en" to english, "pl" to polish)
            .flatMap { (locale, values) ->
                values.filter { (key, value) -> isActionLabel(key) && trailingPeriodOnSingleSentence(value) }
                    .map { (key, value) -> "$locale/$key: «${value.trim()}»" }
            }

        assertTrue(
            "a button or short label is a signpost, not a sentence — the " +
                "interface keeps them free of a trailing full stop (a " +
                "multi-sentence text keeps its punctuation): $offenders",
            offenders.isEmpty()
        )
    }

    @Test
    fun `a multi-sentence text keeps its sentence punctuation`() {
        val offenders = listOf("uk" to ukrainian, "en" to english, "pl" to polish)
            .flatMap { (locale, values) ->
                values.filter { (_, value) -> multiSentenceWithoutFinalPunctuation(value) }
                    .map { (key, value) -> "$locale/$key: «${value.trim()}»" }
            }

        assertTrue(
            "a text of several sentences keeps its sentence punctuation — the " +
                "copy pass removes full stops from LABELS, never from prose: $offenders",
            offenders.isEmpty()
        )
    }

    // --- AC-4: no exclamation marks ------------------------------------------

    @Test
    fun `no interface line in any locale contains an exclamation mark`() {
        val offenders = listOf("uk" to ukrainian, "en" to english, "pl" to polish)
            .flatMap { (locale, values) ->
                values.filter { (_, value) -> '!' in value }
                    .map { (key, value) -> "$locale/$key: «${value.trim()}»" }
            }

        assertTrue(
            "the interface stays calm: no line in any of the three locales may " +
                "carry an exclamation mark: $offenders",
            offenders.isEmpty()
        )
    }

    // --- reading --------------------------------------------------------------

    /** Parses `<string>` and `<plurals>` values out of a locale directory. */
    private fun valuesIn(directory: String): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        val stringNode = Regex("""<string\s+name="([^"]+)"[^>]*>(.*?)</string>""", RegexOption.DOT_MATCHES_ALL)
        val pluralNode = Regex("""<plurals\s+name="([^"]+)"[^>]*>(.*?)</plurals>""", RegexOption.DOT_MATCHES_ALL)
        (File(res, directory).listFiles() ?: emptyArray())
            .filter { it.isFile && it.name.endsWith(".xml") }
            .sortedBy { it.name }
            .forEach { file ->
                val text = file.readText(charset = Charsets.UTF_8)
                stringNode.findAll(text).forEach { out[it.groupValues[1]] = it.groupValues[2] }
                pluralNode.findAll(text).forEach { out[it.groupValues[1]] = it.groupValues[2] }
            }
        return out
    }

    private fun words(value: String): List<String> =
        WORD.findAll(value).map { it.value.lowercase() }.toList()

    /**
     * Singular forms of address, derived from the corpus: every plural
     * imperative in the resources yields its singular counterpart
     * («спробуйте» → «спробуй», «оберіть» → «обери»), so the twin of any new
     * plural line is forbidden without a second list to maintain.
     */
    private fun forbiddenSingularForms(corpus: Collection<String>): Set<String> {
        val derived = mutableSetOf<String>()
        corpus.forEach { value ->
            words(value).forEach { word ->
                when {
                    word.endsWith("йте") -> derived += word.dropLast(2)
                    word.endsWith("іть") -> derived += word.dropLast(3) + "и"
                }
            }
        }
        return derived + SINGULAR_PRONOUNS + EXPLICIT_SINGULAR_FORMS
    }

    /** AC-2: a title value reused by a key OUTSIDE the empty-state-title role. */
    private fun titleCollisions(locale: String, values: Map<String, String>): List<String> {
        val byValue = values.entries.groupBy({ it.value.trim() }, { it.key })
        return EMPTY_STATE_TITLES.mapNotNull { key ->
            val title = values[key]?.trim() ?: return@mapNotNull null
            val foreign = byValue[title].orEmpty().filterNot { it in EMPTY_STATE_TITLES }
            if (foreign.isEmpty()) null
            else "$locale/$key «$title» is also rendered as ${foreign.joinToString()}"
        }
    }

    /**
     * The action-role keys: a name that marks an action, NOT a body, error,
     * hint, status, title or accessibility sentence (those legitimately end with
     * a full stop).
     */
    private fun isActionLabel(key: String): Boolean =
        ACTION_SUFFIXES.any { key.endsWith(it) } &&
            BODY_MARKERS.none { key.contains(it) }

    /** A single sentence that still ends with a period — a label painted as prose. */
    private fun trailingPeriodOnSingleSentence(value: String): Boolean {
        val stripped = value.trim().trimEnd('»', '”', '"')
        return !SENTENCE_BOUNDARY.containsMatchIn(stripped) && stripped.endsWith('.')
    }

    /**
     * Several sentences, no final sentence punctuation. A trailing placeholder
     * argument («Pause. %1$s, %2$s») is not a sentence of its own, so those
     * values are read as punctuation-correct.
     */
    private fun multiSentenceWithoutFinalPunctuation(value: String): Boolean {
        val stripped = value.trim().trimEnd('»', '”', '"')
        if (!SENTENCE_BOUNDARY.containsMatchIn(stripped)) return false
        if ('%' in value) return false
        return !TERMINAL_PUNCTUATION.containsMatchIn(stripped)
    }

    private companion object {

        val WORD = Regex("[А-Яа-яІіЇїЄєҐґ'’]+")
        val SENTENCE_BOUNDARY = Regex("""[.!?…]\s+\S""")
        val TERMINAL_PUNCTUATION = Regex("""[.!?…]$""")

        /** Singular forms of address the interface may never use. */
        val SINGULAR_PRONOUNS = setOf(
            "ти", "твій", "твоя", "твоє", "твої", "твого", "твоєї", "твоїх",
            "тобі", "тебе", "тобою", "твоєму", "твоїм", "твоїй", "твоєю"
        )

        /**
         * Singular imperatives with no plural twin in the resources, so the
         * corpus derivation above cannot reach them. Keep this list minimal;
         * a form whose plural exists belongs to the derivation, not here.
         */
        val EXPLICIT_SINGULAR_FORMS = setOf("вкажи", "підтвердите")

        /**
         * Every key that renders as an empty-state title. Reusing one of these
         * values on another absence surface in the SAME role is legal, which is
         * why the AC-2 check compares against keys outside this set.
         */
        val EMPTY_STATE_TITLES = setOf(
            "feed_empty_title",
            "feed_filters_empty_title",
            "home_search_no_results",
            "manual_add_search_empty",
            "lib_no_results_title",
            "search1826_no_results",
            "collection1826_empty",
            "collection_detail_empty",
            "listen_empty_title",
            "library_empty_title",
            "achievements_empty_title",
            "friends_empty_no_friends_title",
            "friends_empty_no_posts_title",
            "lib_saved_empty_bookmarks_title",
            "lib_saved_empty_people_title",
            "lib_year_empty_title",
            "lib_imported_empty_title",
            "download_manager_empty_title",
            "home_empty_catalog_title",
            "secondary_genre_empty",
            "secondary_people_empty",
            "secondary_person_books_empty",
            "secondary_series_empty",
            "secondary_library_rating_empty",
            "curator_profile_empty"
        )

        /** Key-name endings that mark an action role. */
        val ACTION_SUFFIXES = listOf(
            "_action", "_retry", "_cancel", "_confirm", "_save", "_done", "_close",
            "_back", "_delete", "_remove", "_refresh", "_open", "_continue", "_play",
            "_pause", "_send", "_submit", "_add", "_start", "_stop", "_reset",
            "_clear", "_apply", "_allow", "_deny", "_skip", "_next", "_prev",
            "_dismiss", "_edit", "_rename", "_publish", "_download", "_share",
            "_copy", "_restore", "_undo", "_expand", "_collapse", "_hide", "_show",
            "_select", "_choose", "_filter", "_sort"
        )

        /** Name fragments that mark a sentence-bearing role, never a label. */
        val BODY_MARKERS = listOf(
            "status", "error", "empty", "body", "hint", "title", "desc", "description",
            "message", "note", "question", "summary", "reason", "failed", "required",
            "unavailable", "a11y"
        )
    }
}
