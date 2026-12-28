package com.slukhayka.audiobooks.data.recommend

import com.slukhayka.audiobooks.data.recommend.RecommendationEngine.Candidate
import com.slukhayka.audiobooks.data.recommend.RecommendationEngine.Recommendation
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class RecommendationJournalTest {
    private var now = 100 * DAY_MS
    private var disk: String? = null
    private var account: String? = "alice"
    private var enabled = true
    private val book = Candidate("work", "Новела", description = "private blurb")
    private val picks = listOf(Recommendation(book, .7, "Intermezzo"))
    private fun reopen() = RecommendationJournal({ disk }, { disk = it }, { account }, { enabled }, { now })
    private val journal = reopen()

    @Test fun `a restart restores the order and reasons using current catalog metadata`() {
        val other = Candidate("other", "Історія")
        journal.store("day1", picks + Recommendation(other, .2, "", isExploration = true), account)
        assertFalse(disk!!.contains("private blurb"))
        val restored = reopen().cached("day1", listOf(other, book.copy(coverImageUrl = "fresh")))!!
        assertEquals(listOf("work" to "Intermezzo", "other" to ""), restored.map { it.candidate.id to it.reasonTitle })
        assertEquals("fresh", restored.first().candidate.coverImageUrl)
        assertNull(reopen().cached("day1", listOf(other)))
        assertNull(reopen().cached("day2", listOf(book, other)))
    }

    @Test fun `a later duplicate with a hidden author cannot replace the ranked book on restart`() {
        val catalog = listOf(book.copy(author = "Олена"), book.copy(author = "Іван"))
        val ranked = LocalRecommendationRanker().rank(catalog, emptyList(), excludedAuthors = setOf("Іван"))
        assertEquals("Олена", ranked.single().candidate.author)
        journal.store("day1", ranked, account)
        assertEquals(ranked, reopen().cached("day1", catalog))
    }

    @Test fun `account switch opt out and corrupt disk never reveal a previous pick`() {
        journal.store("v", picks, account)
        account = "bob"
        assertNull(reopen().cached("v", listOf(book)))
        journal.store("v", picks, "alice")
        assertNull(reopen().cached("v", listOf(book)))
        journal.store("v", picks, account)
        enabled = false
        assertNull(reopen().cached("v", listOf(book)))
        enabled = true
        disk = "{broken"
        assertNull(reopen().cached("v", listOf(book)))
    }

    @Test fun `only seen cards rotate on later days and expire`() {
        journal.store("v", picks + Recommendation(Candidate("unseen", "Інша"), .4, ""), account)
        repeat(3) { journal.shown("work") }
        assertTrue(reopen().recentlyShown().isEmpty())
        now += DAY_MS
        assertEquals(setOf("work"), reopen().recentlyShown())
        now += 3 * DAY_MS
        assertTrue(reopen().recentlyShown().isEmpty())
        assertEquals(1, reopen().outcomes(emptySet()).pending)
    }

    @Test fun `a different card tapped before its first impression cancels the previous choice`() {
        journal.store("v", picks + Recommendation(Candidate("other", "Інша"), .4, ""), account)
        journal.shown("work")
        journal.bind("work", "work")
        journal.bind("other", "other")
        assertFalse(reopen().started("work", "a"))
        assertFalse(reopen().started("other", "b"))
    }

    private fun choose() {
        journal.store("v", picks, account)
        journal.shown("work")
        journal.choose("work")
    }

    @Test fun `a fresh catalog or search launch cancels the pending choice even for the same work`() {
        choose()
        journal.bind(null, "work")
        assertFalse(reopen().started("work", "a"))
    }

    @Test fun `only an explicit edition switch within the chosen work preserves attribution`() {
        choose()
        journal.bind(null, "other", changingEdition = true)
        assertFalse(journal.started("work", "a"))
        choose()
        journal.bind(null, "work", changingEdition = true)
        assertTrue(reopen().started("work", "b"))
    }

    private fun listenUntilJustBeforeMidnight() {
        now = LocalDate.of(2026, 1, 15).atTime(17, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        choose()
        journal.started("work", "a")
        now += 120_000
        assertTrue(journal.played("a", 120_000, 120_000))
        val afterQualification = disk
        repeat(30) {
            now += 1000
            journal.played("a", 1000, 121_000L + it * 1000)
        }
        assertEquals(afterQualification, disk)
        val rest = 7 * 3_600_000L - 180_000
        now += rest
        journal.played("a", rest, 150_000 + rest)
    }

    @Test fun `a chapter callback across midnight cannot turn continuous playback into a return`() {
        listenUntilJustBeforeMidnight()
        now += 30_000
        journal.started("work", "a")
        journal.played("a", 120_000, 120_000)
        now += 14 * DAY_MS
        assertEquals(0, journal.outcomes(emptySet()).successful)
    }

    @Test fun `a one minute pause after a long listen is not a return even after process death`() {
        listenUntilJustBeforeMidnight()
        now += 60_000
        val resumed = reopen()
        resumed.started("work", "b")
        resumed.played("b", 120_000, 120_000)
        now += 14 * DAY_MS
        assertEquals(0, resumed.outcomes(emptySet()).successful)
    }

    @Test fun `a stopped session one millisecond short of the gap cannot qualify as a return`() {
        listenUntilJustBeforeMidnight()
        journal.stopped()
        now += 6 * 3_600_000L - 1
        val resumed = reopen()
        resumed.started("work", "a")
        resumed.played("a", 120_000, 120_000)
        now += 14 * DAY_MS
        assertEquals(0, resumed.outcomes(emptySet()).successful)
    }

    @Test fun `six hours from the last heard interval on the previous day is enough`() {
        now = LocalDate.of(2026, 1, 15).atTime(21, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        choose()
        journal.started("work", "a")
        journal.played("a", 120_000, 120_000)
        now += 30_000
        journal.played("a", 30_000, 150_000)
        journal.stopped()
        now += 6 * 3_600_000L
        val resumed = reopen()
        resumed.started("work", "b")
        resumed.played("b", 120_000, 120_000)
        now += 14 * DAY_MS
        assertEquals(1, resumed.outcomes(emptySet()).successful)
    }

    @Test fun `one confirmed start followed by another edition next day counts once after fourteen days`() {
        choose()
        assertTrue(journal.started("work", "a"))
        assertFalse(journal.started("work", "a"))
        assertTrue(journal.played("a", 120_000, 120_000))
        now += DAY_MS
        val resumed = reopen()
        assertFalse(resumed.started("work", "b"))
        assertFalse(resumed.played("b", 120_000, 120_000))
        assertEquals(0, reopen().outcomes(emptySet()).observed)
        now += 13 * DAY_MS
        assertEquals(RecommendationJournal.Outcomes(1, 1, 0), reopen().outcomes(emptySet()))
        assertEquals(0, reopen().outcomes(setOf("work")).successful)
        now += 15 * DAY_MS
        assertEquals(0, reopen().outcomes(emptySet()).observed)
    }

    @Test fun `a short book completed on the first day succeeds`() {
        choose()
        journal.started("work", "a", 60_000)
        assertFalse(journal.played("a", 29_999, 29_999))
        assertTrue(journal.played("a", 18_001, 48_000))
        journal.completed("a")
        now += 14 * DAY_MS
        assertEquals(1, journal.outcomes(emptySet()).successful)
    }

    @Test fun `opening buffering cancellation another book and stale playback give no credit`() {
        choose()
        journal.completed("a")
        journal.cancelChoice()
        assertFalse(journal.started("work", "a"))
        choose()
        assertFalse(journal.started("other", "b"))
        assertFalse(journal.started("work", "a"))
        choose()
        now += DAY_MS
        assertFalse(journal.started("work", "a"))
        now += 13 * DAY_MS
        assertEquals(RecommendationJournal.Outcomes(1, 0, 0), journal.outcomes(emptySet()))
    }

    @Test fun `a hide or description correction invalidates a saved shelf before display`() {
        fun revision(rows: List<Candidate>, hidden: Set<String>) = shelfRevision(
            4, false, null, rows, emptyList(), hidden, emptySet(), emptyMap(), emptyMap())
        val rows = listOf(book)
        journal.store(revision(rows, emptySet()), picks, account)
        assertNull(journal.cached(revision(rows, setOf("work")), rows))
        val corrected = listOf(book.copy(description = "Інша тема"))
        assertNull(journal.cached(revision(corrected, emptySet()), corrected))
    }

    @Test fun `owner changes while opening the journal cannot relabel a shelf`() {
        var reads = 0
        val changing = RecommendationJournal({ disk }, { disk = it },
            { if (++reads == 1) "alice" else "bob" }, { true }, { now })
        changing.store("v", picks, "alice")
        account = "bob"
        assertNull(reopen().cached("v", listOf(book)))
    }

    @Test fun `the impression anchors both deadlines and a late choice cannot restart the timer`() {
        choose()
        now += 29 * 60_000
        journal.choose("work")
        now += 60_000
        assertFalse(journal.started("work", "a"))
        now += 22 * 3_600_000L + 30 * 60_000
        journal.choose("work")
        now += 23 * 3_600_000L
        assertFalse(journal.started("work", "a", 60_000))
        journal.played("a", 60_000, 60_000)
        now += 3_600_000L
        journal.completed("a")
        now += 14 * DAY_MS
        assertEquals(0, journal.outcomes(emptySet()).successful)
    }

    @Test fun `a completion callback cannot turn repeated ranges or unknown duration into success`() {
        for (duration in listOf(0L, 100_000L)) {
            journal.clear()
            choose()
            journal.started("work", "a", duration)
            repeat(4) { journal.played("a", 40_000, 40_000) }
            journal.completed("a")
            now += 14 * DAY_MS
            assertEquals(0, journal.outcomes(emptySet()).successful)
        }
    }

    @Test fun `a return needs another qualified interval in the first week`() {
        choose()
        journal.started("work", "a")
        assertFalse(journal.played("a", 119_999, 119_999))
        assertTrue(journal.played("a", 1, 120_000))
        now += DAY_MS
        journal.started("work", "a")
        journal.played("a", 119_999, 239_999)
        now += 6 * DAY_MS
        journal.started("work", "a")
        journal.played("a", 120_000, 360_000)
        now += 7 * DAY_MS
        assertEquals(0, journal.outcomes(emptySet()).successful)
    }

    @Test fun `a stopped session cannot complete a book by combining partial plays`() {
        choose()
        journal.started("work", "a", 100_000)
        assertTrue(journal.played("a", 55_000, 55_000))
        journal.stopped()
        assertFalse(journal.tracks("a"))
        journal.started("work", "a", 100_000)
        journal.played("a", 45_000, 100_000)
        journal.completed("a")
        now += 14 * DAY_MS
        assertEquals(0, journal.outcomes(emptySet()).successful)
    }
}
