package com.slukhayka.audiobooks.data.universe

import com.slukhayka.audiobooks.data.source.HttpFetcher
import java.io.File
import java.net.URLEncoder
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking

/**
 * Spec-26 T4 — the residual measurement. Runs the FIXED Wikidata provider
 * (T2: author in the search query; T3: retry-with-backoff on 429) over a
 * real catalog sample and classifies every miss by cause, writing a report.
 *
 * Variant A uses the shipped author-constrained search with title fallback.
 * On a miss, variant B limits search to the title. Both require the same
 * author verification, series resolution and chain placement. Neither uses
 * the device-only ML Kit translator.
 *
 * Run via `./gradlew runUniverseResidualEval` (JavaExec on the host JVM).
 * Throttle discipline: EVERY request is paced [requestPaceMillis] apart —
 * the within-book burst is what triggers Wikidata's rate-limit window (a
 * 2.5 s between books was NOT enough; 1 s between requests is). 429s that
 * still slip through are a measured category, not a crash. Arguments (also
 * via `--args="path paceMs limit"`):
 *   [0] report path (default docs/specs/2026-08-16-universe-residual-report.md)
 *   [1] request pace, ms (default 1000)
 *   [2] book limit (default the whole sample)
 */
object RunUniverseResidualEval {

    private val CATALOG_RESOURCE = "/recommend/eval-catalog.tsv"
    private val OUTCOME_LABELS = mapOf(
        "resolved" to "розпізнано (поточний шлях)",
        "title_only_recovers" to "розпізнано лише за назвою",
        "not_on_wikidata" to "немає на Wikidata",
        "author_mismatch" to "не зійшовся автор",
        "no_series_claim" to "немає P179",
        "chain_unplaceable" to "ланцюг не будується",
        "throttled" to "тротлінг (429)"
    )
    /** The genuine residual — misses that even title-only cannot cure. */
    private val RESIDUAL_CAUSES = setOf(
        "not_on_wikidata", "author_mismatch", "no_series_claim", "chain_unplaceable", "throttled"
    )

    private data class Book(val title: String, val author: String)

    private val fetcher by lazy { HttpFetcher() }
    private var requestPaceMillis: Long = 1_000L

    @JvmStatic
    fun main(args: Array<String>) {
        val reportFile = File(
            args.getOrNull(0)
                ?: "docs/specs/2026-08-16-universe-residual-report.md"
        )
        this.requestPaceMillis = args.getOrNull(1)?.toLongOrNull() ?: 1_000L
        val limit = args.getOrNull(2)?.toIntOrNull() ?: Int.MAX_VALUE

        val books = loadCatalog().take(limit)
        println("Spec-26 T4 residual measurement: ${books.size} books, ${requestPaceMillis}ms between requests")

        val counts = linkedMapOf<String, Int>()
        val misses = mutableListOf<Triple<String, String, String>>() // title, author, cause

        runBlocking {
            books.forEachIndexed { index, book ->
                val outcome = classify(book.title, book.author) { url -> pacedFetch(url) }
                counts[outcome] = (counts[outcome] ?: 0) + 1
                if (outcome != "resolved") misses += Triple(book.title, book.author, outcome)
                println("[${index + 1}/${books.size}] ${book.title} — ${book.author} → $outcome")
            }
        }

        reportFile.parentFile?.mkdirs()
        reportFile.writeText(buildReport(books.size, counts, misses))
        println()
        printSummary(counts, books.size)
        println("Report: ${reportFile.absolutePath}")
    }

    internal suspend fun classify(
        title: String,
        author: String,
        fetch: suspend (String) -> WikidataResponse
    ): String {
        val diagnostics = mutableSetOf<ResolutionDiagnostic>()
        val shipped = WikidataSeriesProvider(fetch = fetch, diagnostic = { diagnostics += it })
        if (shipped.resolve(title, author) != null) return "resolved"
        if (ResolutionDiagnostic.THROTTLED in diagnostics) return "throttled"

        // Suppress author lookup and CirrusSearch, keeping entity fetches
        // for P50 and the full series walk, including P629 and P921.
        val titleQuery = "&search=" + URLEncoder.encode(title, "UTF-8")
        val titleOnly = WikidataSeriesProvider(
            fetch = { url ->
                if ("action=wbgetentities&" in url || url.endsWith(titleQuery)) fetch(url)
                else WikidataResponse(200, "")
            },
            diagnostic = { diagnostics += it }
        )
        if (titleOnly.resolve(title, author) != null) return "title_only_recovers"
        return when {
            ResolutionDiagnostic.THROTTLED in diagnostics -> "throttled"
            ResolutionDiagnostic.CHAIN_UNPLACEABLE in diagnostics -> "chain_unplaceable"
            ResolutionDiagnostic.NO_SERIES_CLAIM in diagnostics -> "no_series_claim"
            ResolutionDiagnostic.AUTHOR_MISMATCH in diagnostics -> "author_mismatch"
            ResolutionDiagnostic.SEARCH_MISS in diagnostics -> "not_on_wikidata"
            // A chain with an unlabelled head cannot name a universe.
            else -> "chain_unplaceable"
        }
    }

    /** Pace every request, then retry 429s (same backoff as the provider). */
    private suspend fun pacedFetch(url: String, attempts: Int = 3): WikidataResponse {
        delay(requestPaceMillis)
        var attempt = 1
        while (true) {
            val (status, body) = fetcher.getTextResult(url)
            val result = WikidataResponse(status, body)
            if (result.statusCode != 429 || attempt >= attempts) return result
            delay(500L * (1L shl (attempt - 1)))
            attempt++
        }
    }

    private fun loadCatalog(): List<Book> {
        val lines = RunUniverseResidualEval::class.java.getResourceAsStream(CATALOG_RESOURCE)
            ?.bufferedReader()?.readLines()
            ?: error("catalog fixture not found: $CATALOG_RESOURCE")
        return lines.drop(1).filter { it.isNotBlank() }.mapNotNull { line ->
            val parts = line.split("\t")
            if (parts.size < 3) null
            else Book(parts[1].trim(), parts[2].trim())
        }.filter { it.title.isNotBlank() && it.author.isNotBlank() }
    }

    private fun buildReport(
        total: Int,
        counts: Map<String, Int>,
        misses: List<Triple<String, String, String>>
    ): String {
        val resolved = counts["resolved"] ?: 0
        val recovered = counts["title_only_recovers"] ?: 0
        val residual = counts.entries.filter { it.key in RESIDUAL_CAUSES }.sumOf { it.value }
        val rows = OUTCOME_LABELS.keys.mapNotNull { cause ->
            val count = counts[cause] ?: return@mapNotNull null
            "| ${OUTCOME_LABELS[cause]} | $count | ${"%.1f".format(count * 100.0 / total)}% |"
        }.joinToString("\n")

        val missLines = misses.joinToString("\n") { (title, author, cause) ->
            "- **$title** ($author) — ${OUTCOME_LABELS[cause]}"
        }

        return """
            |# Замір залишку резолюції всесвітів (spec-26 T4)
            |
            |**Дата:** ${java.time.LocalDate.now()}
            |**Вибірка:** $total книг із `app/src/test/resources/recommend/eval-catalog.tsv` (реальний каталог).
            |**Варіант A:** виправлений Wikidata-провайдер (T2 — автор у запиті, T3 — retry на 429), реальний транспорт, жива API.
            |**Варіант B:** title-only контрфактуал (для промахів A) — пошук лише за назвою. Провайдер так само перевіряє автора й визначає місце серії в ланцюгу.
            |**Обмеження:** ML Kit переклад (T1) — device-only, у JVM-харнесі вимкнений (його ефект відомий: твори без uk-лейблів, як якір «Трохи ненависті», резолвляться через ru-переклад).
            |
            |## Підсумок
            |
            |Поточний шлях розпізнає **$resolved** з $total (${"%.1f".format(resolved * 100.0 / total)}%). Ще **$recovered** книг (${"%.1f".format(recovered * 100.0 / total)}%) вдалося розпізнати лише за назвою.
            |
            |**Справжній залишок** (не закривається навіть title-only) — **$residual** книг (${"%.1f".format(residual * 100.0 / total)}%).
            |
            |## Розбивка за причинами
            |
            || Причина | Книг | Частка |
            || --- | ---: | ---: |
            |$rows
            |
            |## Нерозпізнані книги (варіант A)
            |
            |$missLines
            |
            |## Висновок про обсяг спільної бази
            |
            |Firestore зберігає одну резолюцію на розпізнану книгу (`universe_resolutions/{workId}`, ~0.5 КБ на документ). Поточний шлях наповнить базу ≈ **$resolved документами** (одиниці КБ — безкоштовний тариф 1 ГБ із величезним запасом), і кожен наступний користувач читає готове, не б'ючи Wikidata.
            |
            |Повторний пошук лише за назвою дав ще **$recovered** резолюцій. **Справжній залишок — $residual книг (${"%.1f".format(residual * 100.0 / total)}%)** — спільна база не закриє в принципі: резолюція не відбулась, писати нічого. Цей обсяг мають покривати курований ассет + канал фідбеку (скарга → перерезолюція → виправлення).
        """.trimMargin()
    }

    private fun printSummary(counts: Map<String, Int>, total: Int) {
        println("=== Summary ===")
        for ((cause, count) in counts) {
            println("  ${OUTCOME_LABELS[cause]}: $count (${"%.1f".format(count * 100.0 / total)}%)")
        }
    }
}
