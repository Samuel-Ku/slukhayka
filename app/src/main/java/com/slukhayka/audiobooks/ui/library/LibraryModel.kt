package com.slukhayka.audiobooks.ui.library

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.slukhayka.audiobooks.R
import com.slukhayka.audiobooks.data.db.AudiobookEntity
import com.slukhayka.audiobooks.data.db.ChapterEntity
import com.slukhayka.audiobooks.data.db.PlaybackProgressEntity
import com.slukhayka.audiobooks.data.listening.bookProgress
import com.slukhayka.audiobooks.data.listening.isBookFinished
import com.slukhayka.audiobooks.data.source.SourceRegistry
import com.slukhayka.audiobooks.data.source.UNKNOWN_SOURCE_ID
import com.slukhayka.audiobooks.data.source.sourceDisplayName
import com.slukhayka.audiobooks.data.source.sourceIdForUrl
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Wayfinder #39 — Медіатека filters, sorting and the unified book card.
 *
 * Pure, platform-free library logic: every rule here is a function of the
 * entities, so the JVM test suite can pin each filter, each sort and the
 * search matching without Robolectric. The screen owns the UI state (which
 * filter/sort is selected); [filterAndSortLibrary] does the work.
 */

/**
 * The library filters (spec-28 #193). The five one-tap statuses live in the
 * visible segmented row (Усі / Нові / Слухаю / Завершені / На пристрої); the
 * three rare filters (Обрані / Локальні / Онлайн) live in the filter sheet.
 *
 * #1163 — the fourth status is «На пристрої» («On device»), not
 * «Завантажені»: it holds the books whose audio is readable on this device —
 * downloads from sources AND readable local copies — while the download manager
 * stays the surface for network downloads only (owner decision 2026-10-11). The
 * ENUM NAME is unchanged on purpose: it is not user-visible, and renaming it
 * would churn the chip's test tag and every golden that names it.
 *
 * spec-46 T08 (#569) — the label is a string resource, never a hardcoded UK
 * literal: a screen outside a composable context (or the EN build) must never
 * read Ukrainian chrome off the enum.
 */
enum class LibraryFilter(@StringRes val labelRes: Int) {
    ALL(R.string.lib_filter_all),
    // Spec-28 #193: «Нові» = never started — a book with no playback progress
    // row at all, completing the Нові/Слухаю/Завершені trilogy.
    NEW(R.string.lib_filter_new),
    LISTENING(R.string.lib_filter_listening),
    COMPLETED(R.string.lib_filter_completed),
    DOWNLOADED(R.string.lib_filter_downloaded),
    LOCAL(R.string.lib_filter_local),
    // Spec-15 T6: the multi-source catalog means "online" is any source, not
    // just 4read — the chip now says what it means.
    ONLINE(R.string.lib_filter_online),
    FAVORITE(R.string.lib_filter_favorite)
}

/** The visible one-tap statuses of the segmented row (spec-28 #193). */
val STATUS_FILTERS: List<LibraryFilter> = listOf(
    LibraryFilter.ALL,
    LibraryFilter.NEW,
    LibraryFilter.LISTENING,
    LibraryFilter.COMPLETED,
    LibraryFilter.DOWNLOADED
)

/** The rare filters hosted in the filter sheet (Обрані / Локальні / Онлайн). */
val SHEET_FILTERS: List<LibraryFilter> = listOf(
    LibraryFilter.FAVORITE,
    LibraryFilter.LOCAL,
    LibraryFilter.ONLINE
)

/** The six library sort modes (нещодавно слухані … за тривалістю). */
enum class LibrarySort(@StringRes val labelRes: Int) {
    RECENTLY_LISTENED(R.string.lib_sort_recently_listened),
    RECENTLY_ADDED(R.string.lib_sort_recently_added),
    TITLE(R.string.lib_sort_title),
    AUTHOR(R.string.lib_sort_author),
    PROGRESS(R.string.lib_sort_progress),
    DURATION(R.string.lib_sort_duration)
}

/**
 * A book as the library card shows it: the entity plus its playback state and
 * the metrics derived from the chapter table. `cumulativePositionSeconds` is
 * the wall-clock position inside the book (chapters before the current one
 * plus the in-chapter offset), so percent and remaining time are honest.
 */
data class LibraryBook(
    val book: AudiobookEntity,
    val progress: PlaybackProgressEntity?,
    val cumulativePositionSeconds: Long,
    val totalDurationSeconds: Long,
    /**
     * #1163 — a whole readable Source of this book exists on the device right
     * now: every track of at least one source points at an existing, non-empty
     * file (computed from the filesystem by
     * `OfflineDownloads.bookIdsOnDevice`). Deliberately NOT
     * [AudiobookEntity.isDownloaded]: that historical flag survives a cleared
     * directory or a hand-deleted file, so it can claim audio the app cannot
     * play.
     */
    val hasReadableLocalCopy: Boolean = false
) {
    val percent: Float
        get() = if (totalDurationSeconds <= 0L) 0f
        else (cumulativePositionSeconds.toFloat() / totalDurationSeconds).coerceIn(0f, 1f)

    /**
     * #1187 — the percent a surface may SHOW, or null when no total proves one.
     *
     * [percent] is 0f when `totalDurationSeconds` is unknown, and that 0 is the
     * sentinel for "no total", never a reading: ADR-0014 renders an unknown
     * duration as nothing, so the card must show no number and draw no bar
     * rather than «0%» (and the a11y state says «Тривалість невідома» instead).
     */
    val knownPercent: Int?
        get() = if (totalDurationSeconds > 0L) (percent * 100f).roundToInt() else null

    val remainingSeconds: Long
        get() = (totalDurationSeconds - cumulativePositionSeconds).coerceAtLeast(0L)

    /**
     * #1163 — «На пристрої»: the honest offline test. A book is on device when
     * its audio really is — a readable copy the app owns, whether it was
     * downloaded from a source or imported from a local folder (whose private
     * copy is the only copy it has, ADR-0057).
     */
    val isOnDevice: Boolean
        get() = hasReadableLocalCopy

    /** Spec-28 #193 — «Нові»: never started, i.e. no playback progress row at all. */
    val isNew: Boolean
        get() = progress == null

    val isListening: Boolean
        get() = progress != null && !isCompleted && percent < 1f

    // The entity's isCompleted flag is currently informational only — the app
    // never writes it (end-of-book detection is the player-redesign ticket,
    // #38). Completion is therefore derived from position: a book whose
    // cumulative position reached its total duration counts as finished.
    //
    // #1174 — and it is derived through the ONE shared rule
    // ([com.slukhayka.audiobooks.data.listening.isBookFinished]), not a local
    // copy: the abandon door refuses a finished book by the very same verdict,
    // so no book can be «Завершена» on this shelf and abandonable on its page.
    val isCompleted: Boolean
        get() = isBookFinished(
            completedManually = progress?.isCompleted == true,
            cumulativePositionSeconds = cumulativePositionSeconds,
            totalDurationSeconds = totalDurationSeconds
        )

    val lastListenedAt: Long
        get() = progress?.lastListenedAt ?: 0L

    /** Local imports carry a blank [AudiobookEntity.sourceUrl]; 4read books carry a URL. */
    val isLocal: Boolean
        get() = book.sourceUrl.isBlank()

    /**
     * Spec-15 T6 — the small source badge of the card: «Локальна» for local
     * imports, else the source's display name (Sluhay, Sound-Books, …) from
     * the URL — never the hardcoded «4read» for a multi-source library.
     *
     * #741 — a removed/scam source is not branded at all: the card shows no
     * provenance chip rather than naming a source the app no longer serves.
     */
    val sourceName: String
        get() {
            val sourceId = sourceIdForUrl(book.sourceUrl)
            // #741 — a removed/scam source is not branded at all.
            // #850 — neither is an unrecognised one: «unknown» is an internal
            // marker, and showing it leaked a raw id into the chip and into
            // the TalkBack state description.
            return if (sourceId == UNKNOWN_SOURCE_ID || SourceRegistry.isScam(sourceId)) {
                ""
            } else {
                sourceDisplayName(sourceId)
            }
        }

    /**
     * spec-46 T08 (#569) — the series line («Сага · Книга 2») is chrome, so it
     * is NOT built here any more: the raw facts stay on the entity and the
     * screen resolves the label from resources (librarySeriesLabel), which is
     * what keeps the EN build free of a hardcoded Ukrainian «Книга».
     */
}

/**
 * Combines the raw flows into library cards. Chapter durations drive both the
 * real total duration (falling back to the book's own stamp when a book has no
 * chapters) and the cumulative position — through the ONE shared rule,
 * [com.slukhayka.audiobooks.data.listening.bookProgress].
 *
 * #1163 — [onDeviceBookIds] is the set of books whose audio is readable on disk
 * right now (`OfflineDownloads.bookIdsOnDevice`). It is a parameter and not a
 * DAO read: the filesystem has no Flow, so the caller owns the moment it is
 * read, and this projection stays pure and testable. The default keeps a caller
 * that knows nothing about copies honest — such a book is simply not claimed as
 * «на пристрої».
 */
fun buildLibraryBooks(
    books: List<AudiobookEntity>,
    progressList: List<PlaybackProgressEntity>,
    chaptersByBook: Map<String, List<ChapterEntity>>,
    onDeviceBookIds: Set<String> = emptySet()
): List<LibraryBook> {
    // Spec-10 T2: positions are per source, so several rows can exist for one
    // book; the card shows the latest (last-listened) one.
    val progressById = progressList
        .groupBy { it.bookId }
        .mapValues { (_, rows) -> rows.maxByOrNull { it.lastListenedAt } }
    return books.map { book ->
        val chapters = chaptersByBook[book.id].orEmpty().sortedBy { it.chapterIndex }
        val progress = progressById[book.id]
        // The site-provided book total is authoritative — unknown (unplayed)
        // chapter durations are spread over the remainder so the book card
        // never shows a shrunken "37:23" for a 16:41:11 book. A local book has
        // no site total: [knownBookTotalSeconds] proves one from its chapters
        // only when EVERY chapter was measured — a partial sum is a count of
        // what has been probed so far, not a shorter book (#1187).
        val facts = bookProgress(chapters, progress, book.totalDurationSeconds)
        LibraryBook(
            book = book,
            progress = progress,
            cumulativePositionSeconds = facts.cumulativePositionSeconds,
            totalDurationSeconds = facts.totalDurationSeconds,
            hasReadableLocalCopy = book.id in onDeviceBookIds
        )
    }
}

/**
 * Applies the quick filter, then the sort, then the search query. The query
 * matches title, author, narrator and series (case-insensitive, trimmed).
 * Sorts are deterministic: every rule ends with a title tie-break.
 */
fun filterAndSortLibrary(
    items: List<LibraryBook>,
    filter: LibraryFilter,
    sort: LibrarySort,
    query: String
): List<LibraryBook> {
    val filtered = items.filter { book -> matchesFilter(book, filter) }
    val trimmed = query.trim()
    val searched = if (trimmed.isEmpty()) filtered else filtered.filter { matchesQuery(it, trimmed) }
    return searched.sortedWith(comparatorFor(sort))
}

private fun matchesFilter(book: LibraryBook, filter: LibraryFilter): Boolean = when (filter) {
    LibraryFilter.ALL -> true
    LibraryFilter.NEW -> book.isNew
    LibraryFilter.LISTENING -> book.isListening
    LibraryFilter.COMPLETED -> book.isCompleted
    // #1163 — the chip is «На пристрої», and it now checks exactly that. The
    // old rule read the historical `book.isDownloaded` flag alone: a local
    // import was listed by the luck of the import writing that flag, and a book
    // whose directory had been cleared stayed listed with nothing to play (the
    // owner decision of 2026-10-11: availability follows the readable Source).
    LibraryFilter.DOWNLOADED -> book.isOnDevice
    LibraryFilter.LOCAL -> book.isLocal
    LibraryFilter.ONLINE -> !book.isLocal
    LibraryFilter.FAVORITE -> book.book.isFavorite
}

private fun matchesQuery(book: LibraryBook, query: String): Boolean {
    val q = query.lowercase(Locale.getDefault())
    fun hit(value: String?) = value?.lowercase(Locale.getDefault())?.contains(q) == true
    return hit(book.book.title) || hit(book.book.author) || hit(book.book.narrator) ||
        hit(book.book.seriesTitle)
}

private fun comparatorFor(sort: LibrarySort): Comparator<LibraryBook> {
    val byTitle = compareBy<LibraryBook> { it.book.title.lowercase(Locale.getDefault()) }
    return when (sort) {
        LibrarySort.RECENTLY_LISTENED -> compareByDescending<LibraryBook> { it.lastListenedAt }.then(byTitle)
        LibrarySort.RECENTLY_ADDED -> compareByDescending<LibraryBook> { it.book.createdAt }.then(byTitle)
        LibrarySort.TITLE -> byTitle
        LibrarySort.AUTHOR -> compareBy<LibraryBook> { it.book.author.isBlank() }
            .thenBy { it.book.author.lowercase(Locale.getDefault()) }
            .then(byTitle)
        LibrarySort.PROGRESS -> compareBy<LibraryBook> { it.percent }.then(byTitle)
        LibrarySort.DURATION -> compareByDescending<LibraryBook> { it.totalDurationSeconds }.then(byTitle)
    }
}

/**
 * The remaining-time unit shapes (v1.4: locale-aware). The bucket strings
 * live in the EN/UK pair (remaining_units_*), so EN no longer renders
 * mixed-language units; implementations are tiny string formatters.
 */
interface RemainingTimeUnits {
    fun hoursMinutes(hours: Long, minutes: Long): String
    fun hours(hours: Long): String
    fun minutes(minutes: Long): String
    fun singleMinute(): String
}

/** The shared bucket logic: picks the shape, the units render the text. */
fun formatRemainingTime(totalSeconds: Long, units: RemainingTimeUnits): String {
    if (totalSeconds <= 0L) return "—"
    val hours = totalSeconds / 3600
    val minutes = (totalSeconds % 3600) / 60
    return when {
        hours > 0L && minutes > 0L -> units.hoursMinutes(hours, minutes)
        hours > 0L -> units.hours(hours)
        minutes > 0L -> units.minutes(minutes)
        else -> units.singleMinute()
    }
}

/** The resource-backed units for composables: the four templates resolve
 * eagerly in the composable body, the returned impl does plain formatting. */
@Composable
fun stringRemainingTimeUnits(): RemainingTimeUnits {
    val hmTemplate = stringResource(R.string.remaining_units_hm)
    val hTemplate = stringResource(R.string.remaining_units_h)
    val mTemplate = stringResource(R.string.remaining_units_m)
    val single = stringResource(R.string.remaining_units_minute)
    return object : RemainingTimeUnits {
        override fun hoursMinutes(hours: Long, minutes: Long) =
            String.format(hmTemplate, hours, minutes)
        override fun hours(hours: Long) =
            String.format(hTemplate, hours)
        override fun minutes(minutes: Long) =
            String.format(mTemplate, minutes)
        override fun singleMinute() = single
    }
}

/** The UK product-copy units for pure (non-composable) call sites — the
 * block reasons and the JVM tests pin the Ukrainian shapes by convention. */
val UK_REMAINING_TIME_UNITS: RemainingTimeUnits = object : RemainingTimeUnits {
    override fun hoursMinutes(hours: Long, minutes: Long) = "$hours год $minutes хв"
    override fun hours(hours: Long) = "$hours год"
    override fun minutes(minutes: Long) = "$minutes хв"
    override fun singleMinute() = "1 хв"
}

/**
 * ADR-0011 — the OTHER rendition cards of a Work: every library card that
 * shares the same Work merge key but is not [selfId]. A Work with several
 * narrations therefore has several cards; the book page shows them in the
 * «Інші начитки» block (sorted by narrator). Blank-key rows (local imports)
 * have no Work and never produce siblings.
 */
fun siblingNarrations(
    books: List<AudiobookEntity>,
    selfId: String,
    mergeKey: String
): List<AudiobookEntity> =
    books.filter { it.mergeKey.isNotBlank() && it.mergeKey == mergeKey && it.id != selfId }
        .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.narrator })

/**
 * spec-54 T14 (#869) — ONE personal card per Work.
 *
 * [siblingNarrations] still answers "which OTHER renditions exist", but the
 * library no longer renders one card per rendition: the listener owns a WORK,
 * and its narrations, sources and readthroughs live in the card's details.
 *
 * The narrations themselves are untouched: each keeps its own progress,
 * bookmarks, downloads and speed, because they stay the very same rows. Only
 * the CARD is shared. A row without a Work key (a local import) is its own
 * card and is never merged by guesswork.
 *
 * The [primary] narration is the card's voice, chosen DETERMINISTICALLY: the
 * first by narrator. Which rendition is actually being listened to is a fact of
 * the progress projection (these rows carry no listening fields by design), so
 * the caller may promote that one — the choice here never depends on chance.
 */
data class WorkCard(
    /** The Work merge key, or "" for a row that has no Work. */
    val workKey: String,
    val primary: AudiobookEntity,
    /** Every narration of the Work, the primary included, in stable order. */
    val narrations: List<AudiobookEntity>
) {
    val hasSeveralNarrations: Boolean get() = narrations.size > 1
}

/** Groups the library rows into Work-level cards, in the listener's order. */
fun workCards(books: List<AudiobookEntity>): List<WorkCard> {
    val order = mutableListOf<String>()
    val groups = linkedMapOf<String, MutableList<AudiobookEntity>>()
    books.forEach { book ->
        // A row without a Work is its OWN card: an unmergeable row can never
        // share a card with another one.
        val key = book.mergeKey.ifBlank { "row:${book.id}" }
        if (key !in groups) {
            groups[key] = mutableListOf()
            order += key
        }
        groups.getValue(key) += book
    }
    return order.map { key ->
        val members = groups.getValue(key).sortedWith(
            compareBy(String.CASE_INSENSITIVE_ORDER) { it.narrator }
        )
        WorkCard(
            workKey = members.first().mergeKey,
            primary = members.first(),
            narrations = members
        )
    }
}

/**
 * spec-54 T14 (#869) — the library's Work-level card, built from the UI rows.
 *
 * This is the step the pure [workCards] projection could not take on its own:
 * here the listening facts ARE present ([LibraryBook.progress]), so the card's
 * [primary] is the rendition the listener is actually in — the one being
 * furthest along, else the first by narrator (several narrations may be "in
 * progress" at once, so "listening" alone cannot name one voice).
 * The OTHER narrations are the card's siblings, each keeping its own progress,
 * bookmarks, downloads and speed: they are the same rows, not copies.
 */
data class WorkBookCard(
    val workKey: String,
    val primary: LibraryBook,
    /** Every narration of the Work, the primary included, by narrator. */
    val narrations: List<LibraryBook>
) {
    val hasSeveralNarrations: Boolean get() = narrations.size > 1
}

/** Groups the library's rows into Work-level cards, in the listener's order. */
fun workBookCards(books: List<LibraryBook>): List<WorkBookCard> {
    val order = mutableListOf<String>()
    val groups = linkedMapOf<String, MutableList<LibraryBook>>()
    books.forEach { entry ->
        // A row without a Work key is its OWN card: an unmergeable import never
        // shares a card with another row.
        val key = entry.book.mergeKey.ifBlank { "row:${entry.book.id}" }
        if (key !in groups) {
            groups[key] = mutableListOf()
            order += key
        }
        groups.getValue(key) += entry
    }
    return order.map { key ->
        val members = groups.getValue(key)
        val narrations = members.sortedWith(
            compareBy(String.CASE_INSENSITIVE_ORDER) { it.book.narrator }
        )
        WorkBookCard(
            workKey = members.first().book.mergeKey,
            primary = primaryBook(narrations),
            narrations = narrations
        )
    }
}

/**
 * The card's voice: the narration the listener is FURTHEST along in, else the
 * first by narrator. `isListening` deliberately does not decide this — several
 * narrations can be "in progress" at once, so it cannot name a single voice;
 * the amount of progress can, and does so deterministically.
 */
private fun primaryBook(members: List<LibraryBook>): LibraryBook =
    members.filter { it.progress != null }.maxByOrNull { it.percent }
        // No progress anywhere: the card still needs ONE voice, and it must not
        // depend on the order the rows happened to arrive in — the id decides.
        ?: members.minByOrNull { it.book.id }!!

/**
 * Header fact for the library subtitle (ADR-0014 / #1890): how many books the
 * header should name. Counts Works (one per [WorkBookCard]), not raw rows, so a
 * Work with several narrations counts once.
 */
fun libraryHeaderBookCount(books: List<LibraryBook>): Int = workBookCards(books).size

/** Header total duration: one primary narration per Work. */
fun libraryHeaderTotalSeconds(books: List<LibraryBook>): Long =
    workBookCards(books).sumOf { it.primary.totalDurationSeconds }
