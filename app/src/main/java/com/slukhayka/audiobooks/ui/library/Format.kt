package com.slukhayka.audiobooks.ui.library

import android.content.res.Resources
import com.slukhayka.audiobooks.R
import java.math.RoundingMode
import java.text.NumberFormat

/**
 * Spec-27 (#184) — the Ukrainian plural helper, applied wherever a count
 * renders with a noun («1 книга», «2 книги», «5 книг»). Pure JVM so the
 * rules are unit-testable without Android.
 *
 * Ukrainian plural rules (nominative/accusative forms passed by the caller):
 *  1 → one; 2–4 → few; 5–20 → many; 21 → one again; 11–14 → many even
 * though they end in 1–4.
 *
 * @param one  the singular form («книга» / «завантажену книгу»)
 * @param few  the 2–4 form («книги» / «завантажені книги»)
 * @param many the 5+ form («книг» / «завантажених книг»)
 */
fun ukPlural(n: Int, one: String, few: String, many: String): String {
    val n100 = n % 100
    val n10 = n % 10
    return when {
        n100 in 11..14 -> many
        n10 == 1 -> one
        n10 in 2..4 -> few
        else -> many
    }
}

/**
 * «2,3 ГБ» / «350 МБ» / «2.3 GB» — a human byte size in the listener's App
 * Locale. Every word and glyph of a byte size is a user-visible string, so the
 * unit comes from the locale resources and the decimal separator from the
 * locale's own number format (ADR-0029, ADR-0033); the formatter itself holds
 * no Ukrainian unit literal.
 *
 * Values under 1 GB render whole MB; anything from 1 GB up renders one
 * decimal place in GB (the size the clear-cache confirm dialog quotes).
 */
fun formatBytes(bytes: Long, resources: Resources): String {
    val locale = resources.configuration.locales[0]
    val megabytes = resources.getString(R.string.storage_size_mb)
    val gigabytes = resources.getString(R.string.storage_size_gb)
    if (bytes <= 0L) return "0 $megabytes"
    val gb = bytes / (1024.0 * 1024 * 1024)
    return if (gb >= 1.0) {
        val number = NumberFormat.getNumberInstance(locale).apply {
            isGroupingUsed = false
            minimumFractionDigits = 1
            maximumFractionDigits = 1
            roundingMode = RoundingMode.HALF_UP
        }
        "${number.format(gb)} $gigabytes"
    } else {
        val number = NumberFormat.getIntegerInstance(locale).apply { isGroupingUsed = false }
        "${number.format(bytes / (1024 * 1024))} $megabytes"
    }
}

/**
 * #899 — the download manager's memory summary: what the downloads occupy on
 * this device and what is still free. The occupied half is the same number
 * the destructive delete quotes ([formatBytes] of the audio cache); the free
 * half is the volume's own available space. Resource-backed so the manager's
 * «зайнято / вільно» line is testable without a screen.
 *
 * The line is a resource with the App Locale's quantity forms (#1870): an EN
 * or PL listener reads «1.0 GB used · 8.0 GB free · 5 audiobooks offline»,
 * while the default Ukrainian stays word-for-word as before.
 */
fun downloadMemorySummaryText(
    occupiedBytes: Long,
    freeBytes: Long,
    offlineBookCount: Int,
    resources: Resources
): String = resources.getQuantityString(
    R.plurals.storage_memory_summary,
    offlineBookCount,
    formatBytes(occupiedBytes, resources),
    formatBytes(freeBytes, resources),
    offlineBookCount
)

/**
 * #899 — one queue row's detail line: how big the copy on disk is and how far
 * the download got. A book whose source exposes no tracks shows only its size
 * («розділів не знайдено» would be a guess about the source, not a fact the
 * queue holds). The chapter noun and its form follow the App Locale's quantity
 * rules; Ukrainian keeps its genitive after «з»: 1 → «розділу», else
 * «розділів».
 */
fun downloadQueueDetailText(
    downloadedChapters: Int,
    totalChapters: Int,
    bytesOnDisk: Long,
    resources: Resources
): String {
    val size = formatBytes(bytesOnDisk, resources)
    if (totalChapters <= 0) return size
    return resources.getQuantityString(
        R.plurals.storage_queue_detail,
        totalChapters,
        size,
        downloadedChapters,
        totalChapters
    )
}

/**
 * #899 — the exact scope of «Прибрати завершені»: the action deletes files,
 * so the dialog quotes how many finished downloads it removes. The whole
 * sentence is a plural resource, so EN/PL listeners confirm in their own
 * language (#1870).
 */
fun removeCompletedConfirmText(bookCount: Int, resources: Resources): String =
    resources.getQuantityString(
        R.plurals.storage_remove_completed_confirm,
        bookCount,
        bookCount
    )

/**
 * Spec-27 (#184) BUG-001 — the exact-scope copy of the clear-cache confirm
 * dialog: how many downloaded books and how much space the action removes,
 * and what survives. Resource-backed so the acceptance criterion («діалог з
 * точною цифрою обсягу») is testable without a screen.
 *
 * #1163 — the count is the SOURCE downloads (the caller excludes local imports)
 * and the copy says so: the private copy that came from a local folder is not a
 * download and is not emptied by this action, so the listener is told what
 * stays instead of inferring it from a sentence about re-downloading.
 *
 * #1870 — the sentence and the book noun are resources with the App Locale's
 * quantity forms; the Ukrainian wording is unchanged.
 */
fun clearCacheConfirmText(bookCount: Int, bytes: Long, resources: Resources): String =
    resources.getQuantityString(
        R.plurals.storage_clear_cache_confirm,
        bookCount,
        bookCount,
        formatBytes(bytes, resources)
    )
