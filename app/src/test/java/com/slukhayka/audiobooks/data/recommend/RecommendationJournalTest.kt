package com.slukhayka.audiobooks.data.recommend

import com.slukhayka.audiobooks.data.recommend.RecommendationEngine.Candidate
import com.slukhayka.audiobooks.data.recommend.RecommendationEngine.Recommendation
import org.junit.Assert.*
import org.junit.Test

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

    private fun choose() {
        journal.store("v", picks, account)
        journal.shown("work")
        journal.choose("work")
    }

    @Test fun `one confirmed start followed by another edition next day counts once after fourteen days`() {
        choose()
        assertTrue(journal.started("work", "a"))
        assertFalse(journal.started("work", "a"))
        now += DAY_MS
        assertFalse(reopen().started("work", "b"))
        assertEquals(0, reopen().outcomes(emptySet()).observed)
        now += 13 * DAY_MS
        assertEquals(RecommendationJournal.Outcomes(1, 1, 0), reopen().outcomes(emptySet()))
        assertEquals(0, reopen().outcomes(setOf("work")).successful)
        now += 15 * DAY_MS
        assertEquals(0, reopen().outcomes(emptySet()).observed)
    }

    @Test fun `a short book completed on the first day succeeds`() {
        choose()
        journal.started("work", "a")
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
}
