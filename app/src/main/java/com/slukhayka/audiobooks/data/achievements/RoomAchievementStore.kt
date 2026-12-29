package com.slukhayka.audiobooks.data.achievements

import com.slukhayka.audiobooks.data.db.AchievementDao
import com.slukhayka.audiobooks.data.db.AchievementEntity
import com.slukhayka.audiobooks.data.db.AchievementFactEntity
import com.slukhayka.audiobooks.data.sha256Hex
import kotlinx.coroutines.flow.map

class RoomAchievementStore(private val dao: AchievementDao, private val now: () -> Long = System::currentTimeMillis) : AchievementStore, AchievementShowcaseStore {
    override fun observeEarned() = dao.observeEarned().map { rows -> rows.map { it.external() } }
    override fun observeFacts() = dao.observeFacts().map { rows -> rows.mapNotNull { row -> AchievementFact.entries.firstOrNull { it.name == row.key } }.toSet() }
    override suspend fun earned() = dao.earned().map { it.external() }
    override suspend fun award(definitions: List<AchievementDefinition>, earnedAt: Long): List<EarnedAchievement> {
        if (definitions.isEmpty()) return emptyList()
        val rows = definitions.map { AchievementEntity(it.id, earnedAt) }
        // Room inserts the batch in one transaction; IGNORE identifies exactly
        // the rows this evaluator won, including races with another evaluator.
        val inserted = dao.insertAwards(rows)
        return rows.zip(inserted).filter { (_, rowId) -> rowId != -1L }.map { (row, _) -> row.external() }
    }
    override suspend fun recordFact(fact: AchievementFact) { dao.insertFact(AchievementFactEntity(fact.name, now())) }

    override suspend fun recordAcceptedReview(documentPath: String) {
        // Edits replace the same document. Keep only a local digest, never the work name or listener id.
        val key = "${AchievementFact.REVIEW_ACCEPTED.name}:${sha256Hex(documentPath.toByteArray())}"
        dao.insertFact(AchievementFactEntity(key, now()))
    }

    /** #1173 (T9) — one durable step per observed action (see [AchievementCounter]). */
    override suspend fun incrementCounter(key: String) { dao.incrementCounter(key) }

    override suspend fun claimNotice(knownIds: Set<String>, seenAt: Long) = dao.claimNotice(knownIds, seenAt)?.external()

    /** ADR-0063 §7 — the startup backfill: record awards, announce nothing. */
    override suspend fun silencePending(knownIds: Set<String>, seenAt: Long) { dao.markPendingSeen(knownIds, seenAt) }

    /** The historical snapshot lands already seen — one insert, no race. */
    override suspend fun awardSilently(
        definitions: List<AchievementDefinition>,
        earnedAt: Long,
        seenAt: Long
    ) {
        if (definitions.isEmpty()) return
        dao.insertAwards(definitions.map { AchievementEntity(it.id, earnedAt, seenAt) })
    }

    // --- #704 (T6) showcase -------------------------------------------------

    override fun observeShowcase() = dao.observePinned().map { rows -> rows.map { it.external() } }

    override suspend fun pin(id: String) = dao.updateShowcase(id, true, now())

    override suspend fun unpin(id: String) = dao.updateShowcase(id, false, now())

    private fun AchievementEntity.external() = EarnedAchievement(id, earnedAt, seenAt)
}
