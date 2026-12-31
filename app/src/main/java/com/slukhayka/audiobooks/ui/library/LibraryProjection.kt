package com.slukhayka.audiobooks.ui.library

import com.slukhayka.audiobooks.data.entries.LibrarySearchCache
import com.slukhayka.audiobooks.data.duration.DurationBuckets

/**
 * #1284 — the ONE projection of the Книги tab's book area.
 *
 * The screen used to keep the pipeline as five separate agreements, each local
 * to it: [filterAndSortLibrary] for the order, [workBookCards] for the Work
 * grouping, a `browsing` flag for the entry form, [libraryGridEntries] for the
 * entries, and a raw index lookup for the viewport. Two of them — the `browsing`
 * handed to the entries builder and the `browsing` handed to the renderer — had
 * to be kept in step by hand, and both mappings (a grid index back to a Work, a
 * book id back to its entry) lived inside the screen's effects.
 *
 * [LibraryProjection] concentrates all of it behind one interface, so the
 * listener-facing rules — the filter/sort order, which narrations share a Work
 * card, which narration speaks for it, the shape of the entry list and the two
 * index mappings — have one home and one test surface. It is a pure value: no
 * flow, no ViewModel, no new adapter (ADR-0008), and the scroll/focus EFFECTS
 * stay in the screen, which is the UI adapter this projection exists to keep
 * thin.
 *
 * ADR-0048: a card is the Work, not the rendition — [cards] keeps every
 * narration of a Work together and each keeps its own progress. ADR-0042: the
 * availability queue is driven by the Work keys of exactly the entries in the
 * viewport; [libraryWorkKeysAt] re-expresses that mapping without changing
 * which Works are checked or how often (no new budget).
 */

/**
 * How the Книги tab builds AND draws its entry list.
 *
 * [browsing] is the shape of the list: the browsing form (the resume card, the
 * section headers and the cover shelf) or the dense form (one header, then a row
 * or a tile per Work). The tab ALWAYS builds the dense form (#885 — the wall of
 * shelves belongs to «Полиці»); the browsing form is still drawn by the shared
 * renderer and pinned by the goldens, so the shape stays expressible rather than
 * deleted.
 *
 * [gridMode] is the listener's own list/grid choice and is a separate field on
 * purpose: it changes how a book is drawn, never which books are shown.
 */
data class LibraryBooksShape(val browsing: Boolean, val gridMode: Boolean) {
    companion object {
        /**
         * The Книги tab's shipped shape: the dense form (#885), in the view the
         * listener picked. One named constructor, so the entry builder and the
         * renderer cannot be handed different shapes.
         */
        fun denseTab(gridMode: Boolean): LibraryBooksShape =
            LibraryBooksShape(browsing = false, gridMode = gridMode)
    }
}

/** A positive sum is a lower bound when another primary has no known duration. */
data class LibraryDuration(val seconds: Long, val isLowerBound: Boolean)

/**
 * A Work-count and duration snapshot: the whole library for Statistics, or a
 * projection's shown cards for the Медіатека header.
 */
class LibraryTotals(books: List<LibraryBook>) {
    val bookCount: Int
    val duration: LibraryDuration?

    init {
        val cards = workBookCards(books)
        bookCount = cards.size
        duration = cards.sumDuration { it.totalDurationSeconds }
    }
}

private inline fun List<WorkBookCard>.sumDuration(
    secondsOf: (LibraryBook) -> Long
): LibraryDuration? {
    var seconds = 0L
    var incomplete = false
    for (card in this) {
        // A finished Edition can have zero remaining even when its duration is known.
        if (DurationBuckets.hasKnownDuration(card.primary.totalDurationSeconds)) seconds += secondsOf(card.primary)
        else incomplete = true
    }
    return if (seconds > 0L) LibraryDuration(seconds, incomplete) else null
}

/**
 * One projection of the Книги tab's book area.
 *
 * [summarisesRemaining] is a SECOND rule, not the entry form: the dense header
 * carries the remaining-time total for a status filter without an active search.
 * Search instead has its compact result summary above the grid. The screen used to keep that rule in the same
 * `browsing` variable that `denseTrailing` and the `remember` keys consumed,
 * while the entry form was a `false` literal written out twice — in the entries
 * builder and again in the renderer. Two facts, one name, and a literal repeated
 * in two places, each free to drift from the other; that is exactly what this
 * module removes. The default «Усі» header must not grow a total it never had.
 */
class LibraryProjection internal constructor(
    /** The Work-level cards, in the listener's order. */
    val cards: List<WorkBookCard>,
    /** The shape the entries are built with AND the shape the renderer must draw. */
    val shape: LibraryBooksShape,
    /** The resume card's Work, or null — the card the browsing form opens with. */
    val continueBook: LibraryBook?,
    /** Whether the dense header carries the remaining-time total. */
    val summarisesRemaining: Boolean,
    private val denseTitle: String,
    private val searchActive: Boolean,
    /**
     * #1285 — book id -> Work key over the WHOLE library, not the filtered
     * rows. The opened narration may stop matching the current filter while
     * another narration of the same Work keeps the card visible; resolving the
     * membership from the filtered cards would lose that card.
     */
    private val workKeyByBookId: Map<String, String>
) {
    /**
     * One row per Work: the narration that speaks for each card.
     *
     * This is the list the entries are built from — never the raw pre-grouping
     * books, so a Work with two narrations cannot become two personal cards
     * (ADR-0048) and cannot be counted twice in the header's total.
     */
    val shownBooks: List<LibraryBook> = cards.map { it.primary }

    /**
     * #1890 — the header's count and duration over the SAME filtered cards the
     * list/grid draw, with each Work counted once through its primary narration.
     */
    val totals: LibraryTotals = LibraryTotals(shownBooks)

    /** Only matching primaries contribute. A search has a count alone. */
    val remainingDuration: LibraryDuration? =
        if (summarisesRemaining) cards.sumDuration { it.remainingSeconds } else null

    /**
     * The entry list, with the dense header's remaining-time total resolved by
     * the caller.
     *
     * [denseTrailing] is a parameter because it is CHROME — a composable read of
     * the string table (spec-46 T08) — while WHETHER the header carries it
     * ([summarisesRemaining]) and WHICH books it describes ([shownBooks]) are
     * this projection's own rules. Splitting it any other way would either put
     * Ukrainian chrome back on the model or need a second copy of the Work
     * grouping to compute the sum.
     */
    fun entries(denseTrailing: String): List<LibraryGridEntry> {
        val entries = libraryGridEntries(
            browsing = shape.browsing,
            gridMode = shape.gridMode,
            visible = shownBooks,
            continueBook = continueBook,
            denseTitle = denseTitle,
            denseTrailing = denseTrailing
        )
        // F30b — the audited chrome included a ≈70 dp «Усі / N книг» header on
        // the UNFILTERED list, repeating what the selected «Усі» chip and the
        // header subtitle already say; it was a quarter of the 400 dp the spec
        // asked to cut to 235. The rule lives in the projection rather than the
        // renderer because the viewport mapping reads THESE indices: removing an
        // item only at draw time would shift every availability key onto the
        // wrong Work. Search already has a compact status/count summary above
        // the grid, so its first entry is the first matching book in both views.
        return if (searchActive || (!shape.browsing && !summarisesRemaining)) {
            entries.filterNot { it is LibraryGridEntry.Section }
        } else {
            entries
        }
    }

    /**
     * #1285 — the index of the entry that represents [bookId]'s Work card.
     *
     * The fast path is the exact book: it is still the card's voice, so its own
     * entry is the anchor. When the primary narration changed while the details
     * were open (the listener started another narration of the same Work), the
     * opened book is no longer the one the card SHOWS — but its Work card is
     * still here. The book's Work key is resolved over the WHOLE library and
     * matched against the cards' grouping keys, so the same card is found even
     * when a filter hides the opened narration itself; never by guessing a
     * narration id or rebuilding the Work grouping in the screen.
     *
     * @return -1 when the Work is not in this projection at all (its card is
     * hidden by the filter/search or gone): the caller keeps its heading
     * fallback and the filter stays as the listener set it.
     */
    fun indexOfReturnAnchor(entries: List<LibraryGridEntry>, bookId: String): Int {
        val direct = libraryIndexOfBook(entries, bookId)
        if (direct >= 0) return direct
        // The Work membership is resolved over the whole library, so a
        // narration that no longer matches the filter cannot hide its card.
        val workKey = workKeyByBookId[bookId] ?: return -1
        val card = cards.firstOrNull { card ->
            card.workKey.ifBlank { "row:${card.primary.book.id}" } == workKey
        } ?: return -1
        return libraryIndexOfBook(entries, card.primary.book.id)
    }
}

/**
 * Projects the library's rows into the Книги tab's one [LibraryProjection].
 *
 * The pipeline is the shipped one, in the shipped order: the quick filter and
 * the search, then the sort, then the Work grouping that picks each card's
 * primary narration. Nothing here guesses a Work for a row that has none — a row
 * with a blank merge key stays its own card ([workBookCards]) and gets no
 * invented identity by title or number.
 */
fun projectLibraryBooks(
    books: List<LibraryBook>,
    filter: LibraryFilter,
    sort: LibrarySort,
    query: String,
    gridMode: Boolean,
    denseTitle: String,
    searchCache: LibrarySearchCache? = null
): LibraryProjection {
    val visible = filterAndSortLibrary(books, filter, sort, query, searchCache)
    // Spec-56 T3 (#730): the resume card is chosen from the WHOLE library, not
    // from the filtered rows — narrowing the list must not lose the book the
    // listener is in the middle of.
    val continueBook = books.filter { it.isListening }.maxByOrNull { it.lastListenedAt }
    return LibraryProjection(
        cards = workBookCards(visible),
        shape = LibraryBooksShape.denseTab(gridMode),
        continueBook = continueBook,
        // #1285 — membership over EVERY row, so the anchor survives a filter
        // that hides the opened narration but keeps its Work card.
        workKeyByBookId = books.associate { book ->
            book.book.id to book.book.mergeKey.ifBlank { "row:${book.book.id}" }
        },
        // The header summarises only a NARROWED-DOWN list. This was the
        // screen's `browsing` variable; it is not the entry form, and the two
        // are kept apart here on purpose.
        summarisesRemaining = filter != LibraryFilter.ALL && query.isBlank(),
        denseTitle = denseTitle,
        searchActive = query.isNotBlank()
    )
}

/**
 * The Work keys of exactly the Works shown at [indices] — the viewport mapping.
 *
 * It reads the entries THE RENDERER DRAWS, never the pre-grouping book list:
 * that is what keeps a header, the resume card, an emptied filter or a merged
 * Work from shifting the availability queue onto a different Work. A row without
 * a Work key (a local import) contributes nothing, exactly as before, so the
 * check budget ADR-0042 pays for is unchanged.
 */
fun libraryWorkKeysAt(
    entries: List<LibraryGridEntry>,
    indices: Iterable<Int>
): List<String> = indices
    .mapNotNull { index -> entries.getOrNull(index)?.shownBook?.book?.mergeKey }
    .filter { it.isNotBlank() }

/**
 * The index of the entry holding [bookId], or -1 — the focus-return anchor.
 *
 * It asks every entry, not just [LibraryGridEntry.BookEntry]: the book may be
 * the browsing form's resume card, and looking only at rows once dropped the
 * focus to the heading (the regression [LibraryGridEntry.showsBook] exists for).
 */
fun libraryIndexOfBook(entries: List<LibraryGridEntry>, bookId: String): Int =
    entries.indexOfFirst { it.showsBook(bookId) }
