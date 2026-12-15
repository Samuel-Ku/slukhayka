package com.slukhayka.audiobooks.ui.library

import com.slukhayka.audiobooks.data.db.AudiobookEntity
import com.slukhayka.audiobooks.data.db.PlaybackProgressEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * issue #1855 — the reason line of a Listen shelf must describe the cards that
 * SURVIVE cross-shelf dedup, not the books it removed.
 *
 * The composer computes a block's reason from its books ([ListenComposer]);
 * [deduplicateListenShelves] then drops every book an earlier shelf already
 * claimed. The bug was that only the book list was rewritten, so «До кінця
 * 10 хв» or «Завершено: 2» kept naming a card that no longer rendered. These
 * tests compose a real library, dedup it, and pin the reason to the remaining
 * cards — with a NON-null reason, which the older dedup fixtures never used.
 */
class ListenShelfReasonAfterDedupTest {

    private val NOW = 1_700_000_000_000L
    private val DAY = 24 * 3600 * 1000L

    // --- fixtures ----------------------------------------------------------

    private fun book(
        id: String,
        title: String,
        totalDurationSeconds: Long = 10 * 3600L,
        isDownloaded: Boolean = false,
        isFavorite: Boolean = false,
        createdAt: Long = 0L
    ) = AudiobookEntity(
        id = id,
        title = title,
        author = "Автор",
        narrator = "Читець",
        description = "",
        coverDrawableRes = 0,
        genre = "",
        sourceUrl = "https://4read.org/$id.html",
        isDownloaded = isDownloaded,
        totalDurationSeconds = totalDurationSeconds
    ).also {
        // ADR-0009: @Ignore projections set in place.
        it.isFavorite = isFavorite
        it.createdAt = createdAt
    }

    private fun progress(bookId: String, position: Long, lastListenedAt: Long) =
        PlaybackProgressEntity(
            editionId = "ed-$bookId",
            bookId = bookId,
            currentChapterIndex = 0,
            currentPositionSeconds = position,
            lastListenedAt = lastListenedAt,
            isCompleted = false
        )

    private fun card(book: AudiobookEntity, progress: PlaybackProgressEntity? = null) =
        LibraryBook(
            book = book,
            progress = progress,
            cumulativePositionSeconds = progress?.currentPositionSeconds ?: 0L,
            totalDurationSeconds = book.totalDurationSeconds
        )

    private val prefs = object : ListenPrefs {
        override val order = emptyList<ListenComposer.BlockId>()
        override val hiddenBlockIds = emptySet<ListenComposer.BlockId>()
        override val dismissedBookIds = emptySet<String>()
    }

    /** The same Ukrainian copy [ListenComposerTest] pins for the composer. */
    private val copy = object : ListenComposer.ListenCopy {
        override fun title(id: ListenComposer.BlockId): String = when (id) {
            ListenComposer.BlockId.HERO -> "Продовжити слухати"
            ListenComposer.BlockId.ALMOST_DONE -> "Майже дочитали"
            ListenComposer.BlockId.RETURN -> "Поверніться"
            ListenComposer.BlockId.NEXT_IN_SERIES -> "Продовжити серію"
            ListenComposer.BlockId.TRAVEL -> "Готово до поїздки"
            ListenComposer.BlockId.SHORT -> "Щось коротке"
            ListenComposer.BlockId.FAVORITE_AUTHORS -> "Улюблені автори"
            ListenComposer.BlockId.RECENTLY_ADDED -> "Нещодавно додані"
            ListenComposer.BlockId.FINISHED -> "Прослухані"
        }

        override fun almostDoneReason(remainingSeconds: Long): String =
            "До кінця " + formatRemainingTime(remainingSeconds, UK_REMAINING_TIME_UNITS)

        override fun returnReason(days: Int): String =
            "Ви слухали $days ${pluralDays(days)} тому"

        override fun nextVolumeReason(seriesTitle: String): String = "Наступний том: $seriesTitle"

        override fun offlineReadyReason(): String = "Завантажено · працює офлайн"

        override fun shortReason(totalDurationSeconds: Long): String {
            val hours = totalDurationSeconds / 3600.0
            val label = if (hours < 1.0) "менше години" else "~${kotlin.math.round(hours).toInt()} год"
            return "$label прослуховування"
        }

        override fun favoriteAuthorReason(): String = "Ви часто слухаєте цього автора"

        override fun addedThisWeekReason(): String = "Додано цього тижня"

        override fun finishedReason(count: Int): String = "Завершено: $count"

        override fun nextSeriesPartCaption(book: LibraryBook): String {
            val index = book.book.seriesIndex
            return if (index != null && index > 0) "Частина $index" else "Наступна частина"
        }
    }

    private fun pluralDays(days: Int): String = when {
        days % 10 == 1 && days % 100 != 11 -> "день"
        days % 10 in 2..4 && days % 100 !in 12..14 -> "дні"
        else -> "днів"
    }

    private fun compose(
        library: List<LibraryBook>,
        finishedWorkIds: Set<String> = emptySet()
    ) = ListenComposer.compose(
        library = library,
        nextInSeries = null,
        prefs = prefs,
        finishedWorkIds = finishedWorkIds,
        now = NOW,
        copy = copy
    )

    private fun List<ListenComposer.Block>.shelf(id: ListenComposer.BlockId) =
        first { it.id == id }

    // --- AC-1: «Майже дочитали» ---------------------------------------------

    @Test
    fun `almost-done reason follows the first book left after dedup`() {
        // The hero is the nearest to the end (95 %, 3 min left) and stands first
        // on the shelf; dedup takes it away, leaving the 82 % book (10 min left).
        val total = 3600L
        val heroNear = card(
            book("near", "Майже", total),
            progress("near", position = 3420L, lastListenedAt = NOW)
        )
        val behind = card(
            book("behind", "Позаду", total),
            progress("behind", position = 2952L, lastListenedAt = NOW - DAY)
        )

        val composed = compose(listOf(heroNear, behind))
        val before = composed.shelf(ListenComposer.BlockId.ALMOST_DONE)
        assertEquals("the fixture must start with the removed book's reason", "До кінця 3 хв", before.reason)

        val after = deduplicateListenShelves(composed).shelf(ListenComposer.BlockId.ALMOST_DONE)
        assertEquals(listOf("behind"), after.books.map { it.book.id })
        assertEquals("До кінця 10 хв", after.reason)
    }

    // --- AC-2: «Прослухані» --------------------------------------------------

    @Test
    fun `finished count equals the cards left after dedup`() {
        // Both books are finished; the favourite one is already shown by the
        // higher «Улюблені автори» shelf, so only one card reaches «Прослухані».
        val favDone = card(
            book("fav", "Улюблена", totalDurationSeconds = 10 * 3600L, isFavorite = true),
            progress("fav", position = 10 * 3600L, lastListenedAt = NOW - DAY)
        )
        val otherDone = card(
            book("other", "Інша", totalDurationSeconds = 10 * 3600L),
            progress("other", position = 10 * 3600L, lastListenedAt = NOW - 2 * DAY)
        )

        val composed = compose(listOf(favDone, otherDone))
        val before = composed.shelf(ListenComposer.BlockId.FINISHED)
        assertEquals("the fixture must count both finished cards", "Завершено: 2", before.reason)

        val after = deduplicateListenShelves(composed).shelf(ListenComposer.BlockId.FINISHED)
        assertEquals(listOf("other"), after.books.map { it.book.id })
        assertEquals("Завершено: 1", after.reason)
    }

    // --- AC-3: «Поверніться» and «Щось коротке» ------------------------------

    @Test
    fun `return reason follows the first dormant book left after dedup`() {
        // The 20-days-ago book is also the hero (most recently listened), so
        // dedup leaves the 30-days-ago one and the line must say 30.
        val total = 10 * 3600L
        val twenty = card(
            book("twenty", "Двадцять", total),
            progress("twenty", position = 100L, lastListenedAt = NOW - 20 * DAY)
        )
        val thirty = card(
            book("thirty", "Тридцять", total),
            progress("thirty", position = 100L, lastListenedAt = NOW - 30 * DAY)
        )

        val composed = compose(listOf(twenty, thirty))
        val before = composed.shelf(ListenComposer.BlockId.RETURN)
        assertEquals("Ви слухали 20 днів тому", before.reason)

        val after = deduplicateListenShelves(composed).shelf(ListenComposer.BlockId.RETURN)
        assertEquals(listOf("thirty"), after.books.map { it.book.id })
        assertEquals("Ви слухали 30 днів тому", after.reason)
    }

    @Test
    fun `short reason follows the first book left after dedup`() {
        // The 1-hour book is the hero and stands first; dedup leaves the
        // 2-hour one, so «~1 год прослуховування» must become «~2 год».
        val oneHour = card(
            book("one", "Одна", totalDurationSeconds = 3600L),
            progress("one", position = 100L, lastListenedAt = NOW)
        )
        val twoHours = card(book("two", "Дві", totalDurationSeconds = 2 * 3600L))

        val composed = compose(listOf(oneHour, twoHours))
        val before = composed.shelf(ListenComposer.BlockId.SHORT)
        assertEquals("~1 год прослуховування", before.reason)

        val after = deduplicateListenShelves(composed).shelf(ListenComposer.BlockId.SHORT)
        assertEquals(listOf("two"), after.books.map { it.book.id })
        assertEquals("~2 год прослуховування", after.reason)
    }

    // --- AC-4: an emptied shelf carries no stale line ------------------------

    @Test
    fun `a shelf emptied by dedup drops its reason instead of naming a removed card`() {
        // The only book is downloaded, so the higher «Готово до поїздки» shelf
        // claims it and «Щось коротке» is emptied.
        val only = card(book("only", "Єдина", totalDurationSeconds = 2 * 3600L, isDownloaded = true))

        val composed = compose(listOf(only))
        assertTrue("the fixture must start with a reason", composed.shelf(ListenComposer.BlockId.SHORT).reason != null)

        val after = deduplicateListenShelves(composed).shelf(ListenComposer.BlockId.SHORT)
        assertTrue("the shelf must render nothing", after.books.isEmpty())
        assertNull("an emptied shelf must not keep the removed book's line", after.reason)
    }

    // --- AC-5: reasons that do not come from the books stay put -------------

    @Test
    fun `dedup leaves static reasons and the hero card untouched`() {
        val heroBook = card(
            book("hero", "Герой", totalDurationSeconds = 10 * 3600L),
            progress("hero", position = 100L, lastListenedAt = NOW)
        )
        val offline = card(book("off", "Офлайн", totalDurationSeconds = 10 * 3600L, isDownloaded = true))
        val favourite = card(book("fav", "Улюблена", totalDurationSeconds = 10 * 3600L, isFavorite = true))
        val fresh = card(book("fresh", "Нова", totalDurationSeconds = 10 * 3600L, createdAt = NOW - DAY))

        val composed = compose(listOf(heroBook, offline, favourite, fresh))
        val deduped = deduplicateListenShelves(composed).associateBy { it.id }

        assertEquals(
            composed.shelf(ListenComposer.BlockId.HERO),
            deduped.getValue(ListenComposer.BlockId.HERO)
        )
        for (id in listOf(
            ListenComposer.BlockId.TRAVEL,
            ListenComposer.BlockId.FAVORITE_AUTHORS,
            ListenComposer.BlockId.RECENTLY_ADDED
        )) {
            assertEquals(
                "the ${id.name} line does not come from its books and must not move",
                composed.shelf(id).reason,
                deduped.getValue(id).reason
            )
        }
    }

    // --- AC-6: a shelf that loses nothing keeps its line --------------------

    @Test
    fun `a shelf that loses no book keeps its reason`() {
        // The hero is a different, barely-started book, so neither
        // «Майже дочитали» card is claimed and its line must stay put.
        val heroBook = card(
            book("hero", "Почата", totalDurationSeconds = 3600L),
            progress("hero", position = 100L, lastListenedAt = NOW)
        )
        val near = card(
            book("near", "Майже", totalDurationSeconds = 3600L),
            progress("near", position = 3420L, lastListenedAt = NOW - DAY)
        )
        val behind = card(
            book("behind", "Позаду", totalDurationSeconds = 3600L),
            progress("behind", position = 2952L, lastListenedAt = NOW - 2 * DAY)
        )

        val composed = compose(listOf(heroBook, near, behind))
        val before = composed.shelf(ListenComposer.BlockId.ALMOST_DONE)
        val after = deduplicateListenShelves(composed).shelf(ListenComposer.BlockId.ALMOST_DONE)

        assertEquals(listOf("near", "behind"), after.books.map { it.book.id })
        assertEquals(before, after)
    }
}
