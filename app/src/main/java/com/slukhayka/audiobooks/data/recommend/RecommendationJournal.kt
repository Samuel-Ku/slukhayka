package com.slukhayka.audiobooks.data.recommend

import com.slukhayka.audiobooks.data.recommend.RecommendationEngine.Candidate
import com.slukhayka.audiobooks.data.recommend.RecommendationEngine.Recommendation
import com.squareup.moshi.JsonClass
import com.squareup.moshi.Moshi
import java.security.MessageDigest
import java.time.Instant
import java.time.ZoneId

internal const val DAY_MS = 86_400_000L
private const val START_WINDOW = 30 * 60_000L
private const val CHECKPOINT_MS = 60_000L
private const val RETURN_GAP = 6 * 3_600_000L
private fun localDay(time: Long) = Instant.ofEpochMilli(time).atZone(ZoneId.systemDefault()).toLocalDate()

/** Only verified clock intervals count. Replaying a range cannot complete a book twice as fast. */
private class ListeningProof(
    val edition: String, val chosen: Long, val returning: Boolean, val duration: Long
) {
    var lastPlayedAt: Long? = null
    var heard = 0L
    private val ranges = mutableListOf<LongRange>()
    fun add(millis: Long, end: Long, speed: Float) {
        heard += millis
        if (duration <= 0 || end <= 0 || speed <= 0) return
        var left = (end - (millis * speed).toLong()).coerceAtLeast(0)
        var right = end.coerceAtMost(duration)
        if (left >= right) return
        val iter = ranges.iterator()
        while (iter.hasNext()) {
            val range = iter.next()
            if (range.first > right || range.last < left) continue
            left = minOf(left, range.first)
            right = maxOf(right, range.last)
            iter.remove()
        }
        if (ranges.size < 256) ranges.add(left..right)
    }
    fun qualified() = heard >= if (duration in 1..239_999) (duration + 1) / 2 else 120_000L
    fun completed() = duration > 0 && ranges.sumOf { it.last - it.first } * 5 >= duration * 4
}

@JsonClass(generateAdapter = true)
internal data class ShelfPick(
    val id: String, val reason: String, val score: Double, val similarity: Double,
    val exploration: Boolean, val source: String?
)

@JsonClass(generateAdapter = true)
internal data class ShelfDay(
    val firstSeen: Long, val revision: String, val seen: List<String>
)

@JsonClass(generateAdapter = true)
internal data class ShelfChoice(
    val id: String, val chosen: Long, val position: Int, val revision: String,
    val started: Long? = null, val edition: String? = null, val succeededAt: Long? = null,
    val qualifiedAt: Long? = null, val lastPlayedBy: Long? = null
)

@JsonClass(generateAdapter = true)
internal data class ShelfState(
    val owner: String, val revision: String = "", val picks: List<ShelfPick> = emptyList(),
    val days: List<ShelfDay> = emptyList(), val choices: List<ShelfChoice> = emptyList()
)

/** Device-only. One shelf and four weeks of observations. Never a source for profile uploads. */
internal class RecommendationJournal(
    private val read: () -> String?,
    private val write: (String?) -> Unit,
    private val owner: () -> String?,
    private val enabled: () -> Boolean,
    private val clock: () -> Long = System::currentTimeMillis
) {
    private val adapter by lazy { Moshi.Builder().build().adapter(ShelfState::class.java) }
    private var proof: ListeningProof? = null
    private var current: ShelfState? = null

    private fun save(state: ShelfState) {
        if (state == current || state.owner != owner().orEmpty() || !enabled()) return
        current = state
        write(adapter.toJson(state))
    }

    @Synchronized fun clear() {
        proof = null
        current = null
        write(null)
    }

    private fun state(now: Long): ShelfState? {
        if (!enabled()) return null
        val account = owner().orEmpty()
        val previous = current ?: runCatching {
            read()?.takeIf { it.length <= 1_000_000 }?.let { adapter.fromJson(it) }
        }.getOrNull()
        val valid = previous?.takeIf { it.owner == account && it.picks.size <= 10 &&
            it.picks.distinctBy { pick -> pick.id }.size == it.picks.size }
        if (valid == null) proof = null
        val floor = now - 28 * DAY_MS
        val result = valid?.copy(
            days = valid.days.filter { it.firstSeen in floor..now },
            choices = valid.choices.filter { it.chosen in floor..now }
        ) ?: ShelfState(account)
        current = previous ?: result
        save(result)
        return result
    }

    /** The caller computes the revision off the UI thread, including all exclusions. */
    @Synchronized fun cached(revision: String, candidates: List<Candidate>): List<Recommendation>? {
        val state = state(clock()) ?: return null
        if (state.revision != revision || state.picks.isEmpty()) return null
        val wanted = state.picks.mapTo(hashSetOf()) { it.id }
        // Match the ranker's first occurrence, including when a later duplicate has a hidden author.
        val rows = candidates.asSequence().filter { it.id in wanted }.distinctBy { it.id }.associateBy { it.id }
        if (state.owner != owner().orEmpty() || !enabled()) return null
        return state.picks.map {
            Recommendation(rows[it.id] ?: return null, it.score, it.reason, it.similarity, it.exploration, it.source)
        }
    }

    @Synchronized fun store(revision: String, picks: List<Recommendation>, account: String?) {
        if (owner() != account) return
        val state = state(clock()) ?: return
        if (state.owner != account.orEmpty() || owner() != account || !enabled()) return
        save(state.copy(revision = revision, picks = picks.take(10).map {
            ShelfPick(it.candidate.id, it.reasonTitle, it.score, it.semanticScore, it.isExploration, it.sourceLabel)
        }))
    }

    @Synchronized fun shown(id: String) {
        val now = clock()
        val state = state(now) ?: return
        if (state.picks.none { it.id == id }) return
        val today = state.days.lastOrNull()?.takeIf { localDay(it.firstSeen) == localDay(now) && it.revision == state.revision }
        if (today != null && (id in today.seen || today.seen.size >= 30)) return
        if (today == null && state.days.count { localDay(it.firstSeen) == localDay(now) } >= 3) return
        val day = today ?: ShelfDay(now, state.revision, emptyList())
        val others = if (today == null) state.days else state.days.dropLast(1)
        save(state.copy(days = others + day.copy(seen = day.seen + id)))
    }

    @Synchronized fun recentlyShown(): Set<String> {
        val day = clock() / DAY_MS
        return state(clock())?.days.orEmpty().filter { day - it.firstSeen / DAY_MS in 1..3 }
            .flatMapTo(hashSetOf()) { it.seen }
    }

    /** Only an explicit switch to another edition of the same work preserves the original choice and its deadline. */
    @Synchronized fun bind(recommendationId: String?, work: String, changingEdition: Boolean = false) {
        if (recommendationId != null && recommendationId == work) {
            choose(work)
        } else if (!changingEdition || state(clock())?.choices?.any { it.started == null && it.id != work } == true) {
            cancelChoice()
        }
    }

    @Synchronized fun choose(id: String) {
        val now = clock()
        val state = state(now) ?: return
        // A quick tap on a different card supersedes the pending choice even
        // before that card has been visible long enough to earn an impression.
        if (state.choices.any { it.started == null && it.id != id }) cancelChoice()
        val position = state.picks.indexOfFirst { it.id == id }
        if (position < 0) return
        if (state.choices.any { it.id == id && it.revision == state.revision && it.started == null }) return
        val shown = state.days.lastOrNull { it.revision == state.revision && id in it.seen } ?: return
        if (now - shown.firstSeen !in 0 until START_WINDOW) return
        val started = state.choices.filter { it.started != null }
        save(state.copy(choices = started.takeLast(279) + ShelfChoice(id, now, position, state.revision)))
    }

    @Synchronized fun cancelChoice() {
        val state = state(clock()) ?: return
        save(state.copy(choices = state.choices.filter { it.started != null }))
    }

    /** Only the player's confirmed start (including Cast) may consume a choice. */
    @Synchronized fun started(work: String, edition: String, duration: Long = 0): Boolean {
        val now = clock()
        val state = state(now)?.withLastPlayback() ?: return false
        val choice = state.choices.lastOrNull { it.id == work && it.succeededAt == null }
        val remaining = state.choices.filter { it.started != null && it != choice }
        val shown = state.days.lastOrNull {
            it.revision == choice?.revision && work in it.seen && choice.chosen - it.firstSeen in 0 until START_WINDOW
        }
        if (choice == null || shown == null || now - shown.firstSeen !in 0 until 7 * DAY_MS ||
            (choice.started == null && now - shown.firstSeen >= START_WINDOW)) {
            proof = null
            save(state.copy(choices = state.choices.filter { it.started != null }))
            return false
        }
        val previous = proof
        val last = choice.lastPlayedBy ?: choice.qualifiedAt
        val returning = choice.qualifiedAt != null && last != null &&
            now - last >= RETURN_GAP && localDay(now) != localDay(last)
        if (previous == null || previous.edition != edition || previous.chosen != choice.chosen || returning) {
            proof = ListeningProof(edition, choice.chosen, returning, duration)
        }
        save(state.copy(choices = remaining + choice.copy(started = choice.started ?: now, edition = edition)))
        return choice.started == null
    }

    private fun ShelfState.withLastPlayback(): ShelfState {
        val active = proof ?: return this
        val last = active.lastPlayedAt ?: return this
        return copy(choices = choices.map {
            if (it.chosen == active.chosen && it.edition == active.edition && it.succeededAt == null)
                it.copy(lastPlayedBy = last) else it
        })
    }

    @Synchronized fun stopped() {
        if (proof != null) state(clock())?.let { save(it.withLastPlayback()) }
        proof = null
    }

    @Synchronized fun tracks(edition: String) = proof?.edition == edition

    /** Bound the last tick from above in case of process death. Normal stops save the exact time. */
    @Synchronized fun played(edition: String, millis: Long, end: Long, speed: Float = 1f): Boolean {
        val active = proof?.takeIf { it.edition == edition && millis > 0 } ?: return false
        val now = clock()
        val state = state(now) ?: return false
        if (active !== proof) return false
        val choice = state.choices.lastOrNull { it.chosen == active.chosen && it.edition == edition } ?: return false
        if (choice.succeededAt != null || now - choice.chosen >= 7 * DAY_MS) return false
        active.add(millis, end, speed)
        active.lastPlayedAt = now
        val first = choice.qualifiedAt
        val updated = when {
            first == null && active.qualified() -> choice.copy(qualifiedAt = now, lastPlayedBy = now + CHECKPOINT_MS)
            first == null -> return false
            active.returning && active.qualified() -> choice.copy(succeededAt = now)
            now > (choice.lastPlayedBy ?: first) -> choice.copy(lastPlayedBy = now + CHECKPOINT_MS)
            else -> return false
        }
        save(state.copy(choices = state.choices.map { if (it == choice) updated else it }))
        return first == null
    }

    @Synchronized fun completed(edition: String) {
        val now = clock()
        val state = state(now) ?: return
        val active = proof?.takeIf { it.edition == edition && it.completed() } ?: return
        save(state.copy(choices = state.choices.map {
            if (it.chosen == active.chosen && it.edition == edition && it.qualifiedAt != null &&
                now - it.chosen < 7 * DAY_MS) it.copy(succeededAt = it.succeededAt ?: now) else it
        }))
        proof = null
    }

    data class Outcomes(val observed: Int, val successful: Int, val pending: Int)

    @Synchronized fun outcomes(disliked: Set<String>): Outcomes {
        val now = clock()
        val state = state(now) ?: return Outcomes(0, 0, 0)
        val mature = state.days.filter { now - it.firstSeen >= 14 * DAY_MS }
        val successes = mature.count { day ->
            state.choices.any { choice ->
                choice.revision == day.revision && choice.id in day.seen && choice.id !in disliked &&
                    choice.chosen in day.firstSeen until day.firstSeen + START_WINDOW &&
                    choice.started != null && choice.started in choice.chosen until day.firstSeen + START_WINDOW &&
                    choice.qualifiedAt != null && choice.succeededAt != null &&
                    choice.succeededAt in choice.qualifiedAt until day.firstSeen + 7 * DAY_MS
            }
        }
        return Outcomes(mature.size, successes, state.days.size - mature.size)
    }
}

/** Length-prefix each value so punctuation inside a title cannot change field boundaries. */
internal fun shelfRevision(
    day: Long, light: Boolean, graph: Long?, candidates: List<Candidate>,
    signals: List<RecommendationEngine.Signal>, hidden: Set<String>, authors: Set<String>,
    popularity: Map<String, Double>, labels: Map<String, String>
): String {
    val digest = MessageDigest.getInstance("SHA-256")
    fun field(value: String) {
        val bytes = value.toByteArray()
        for (shift in 24 downTo 0 step 8) digest.update((bytes.size ushr shift).toByte())
        digest.update(bytes)
    }
    field("shelf-5/$day/$light/$graph")
    field(candidates.size.toString())
    for (book in candidates) {
        field(book.id)
        field(book.title)
        field(book.author)
        field(book.genre)
        field(book.series)
        if (!light) field(book.description)
        field(popularity[book.id].toString())
        field(labels[book.id].orEmpty())
    }
    field(signals.size.toString())
    signals.forEach {
        field(it.id)
        field(it.title)
        field(it.author)
        field(it.genre)
        field(it.series)
        field(it.weight.toString())
    }
    field(hidden.size.toString())
    hidden.sorted().forEach(::field)
    field(authors.size.toString())
    authors.sorted().forEach(::field)
    return digest.digest().joinToString("") { "%02x".format(it) }
}
