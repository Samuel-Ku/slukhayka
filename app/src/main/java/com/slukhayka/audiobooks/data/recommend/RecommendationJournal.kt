package com.slukhayka.audiobooks.data.recommend

import com.slukhayka.audiobooks.data.recommend.RecommendationEngine.Candidate
import com.slukhayka.audiobooks.data.recommend.RecommendationEngine.Recommendation
import com.squareup.moshi.JsonClass
import com.squareup.moshi.Moshi
import java.security.MessageDigest

internal const val DAY_MS = 86_400_000L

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
    val started: Long? = null, val edition: String? = null, val succeededAt: Long? = null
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
    private var current: ShelfState? = null

    private fun save(state: ShelfState) {
        if (state == current) return
        current = state
        write(adapter.toJson(state))
    }

    @Synchronized fun clear() {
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
        return state.picks.map {
            Recommendation(rows[it.id] ?: return null, it.score, it.reason, it.similarity, it.exploration, it.source)
        }
    }

    @Synchronized fun store(revision: String, picks: List<Recommendation>, account: String?) {
        if (owner() != account) return
        val state = state(clock()) ?: return
        save(state.copy(revision = revision, picks = picks.take(10).map {
            ShelfPick(it.candidate.id, it.reasonTitle, it.score, it.semanticScore, it.isExploration, it.sourceLabel)
        }))
    }

    @Synchronized fun shown(id: String) {
        val now = clock()
        val state = state(now) ?: return
        if (state.picks.none { it.id == id }) return
        val today = state.days.lastOrNull()?.takeIf { it.firstSeen / DAY_MS == now / DAY_MS }
        if (today != null && (id in today.seen || today.seen.size >= 30)) return
        val day = today ?: ShelfDay(now, state.revision, emptyList())
        val others = if (today == null) state.days else state.days.dropLast(1)
        save(state.copy(days = others + day.copy(seen = day.seen + id)))
    }

    @Synchronized fun recentlyShown(): Set<String> {
        val day = clock() / DAY_MS
        return state(clock())?.days.orEmpty().filter { day - it.firstSeen / DAY_MS in 1..3 }
            .flatMapTo(hashSetOf()) { it.seen }
    }

    /** Opening another edition of the same work preserves the original choice and its deadline. */
    @Synchronized fun bind(recommendationId: String?, work: String) {
        if (recommendationId != null && recommendationId == work) {
            choose(work)
        } else if (state(clock())?.choices?.any { it.started == null && it.id != work } == true) {
            cancelChoice()
        }
    }

    @Synchronized fun choose(id: String) {
        val now = clock()
        val state = state(now) ?: return
        val position = state.picks.indexOfFirst { it.id == id }
        if (position < 0) return
        val started = state.choices.filter { it.started != null }
        save(state.copy(choices = started.takeLast(279) + ShelfChoice(id, now, position, state.revision)))
    }

    @Synchronized fun cancelChoice() {
        val state = state(clock()) ?: return
        save(state.copy(choices = state.choices.filter { it.started != null }))
    }

    /** Only the player's confirmed start (including Cast) may consume a choice. */
    @Synchronized fun started(work: String, edition: String): Boolean {
        val now = clock()
        val state = state(now) ?: return false
        var consumed = false
        val updated = state.choices.mapNotNull { choice ->
            when {
                choice.started == null -> {
                    if (choice.id != work || now - choice.chosen >= DAY_MS) return@mapNotNull null
                    consumed = true
                    choice.copy(started = now, edition = edition)
                }
                choice.id == work && now - choice.chosen < 14 * DAY_MS ->
                    choice.copy(edition = edition, succeededAt = choice.succeededAt ?:
                        now.takeIf { now / DAY_MS > choice.started / DAY_MS })
                else -> choice
            }
        }
        save(state.copy(choices = updated))
        return consumed
    }

    @Synchronized fun completed(edition: String) {
        val now = clock()
        val state = state(now) ?: return
        save(state.copy(choices = state.choices.map {
            if (it.edition == edition && it.started != null && now - it.chosen < 14 * DAY_MS)
                it.copy(succeededAt = it.succeededAt ?: now) else it
        }))
    }

    data class Outcomes(val observed: Int, val successful: Int, val pending: Int)

    @Synchronized fun outcomes(disliked: Set<String>): Outcomes {
        val now = clock()
        val state = state(now) ?: return Outcomes(0, 0, 0)
        val mature = state.days.filter { now - it.firstSeen >= 14 * DAY_MS }
        val successes = mature.count { day ->
            state.choices.any { choice ->
                choice.revision == day.revision && choice.id in day.seen && choice.id !in disliked &&
                    choice.chosen in day.firstSeen until day.firstSeen + DAY_MS &&
                    choice.started != null && choice.succeededAt != null &&
                    choice.succeededAt < day.firstSeen + 14 * DAY_MS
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
    field("shelf-4/$day/$light/$graph")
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
