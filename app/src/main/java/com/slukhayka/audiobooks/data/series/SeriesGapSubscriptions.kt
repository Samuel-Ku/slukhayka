package com.slukhayka.audiobooks.data.series

import android.content.Context
import com.slukhayka.audiobooks.data.db.AudiobookDao
import com.slukhayka.audiobooks.data.entries.SeriesNumberGap
import com.slukhayka.audiobooks.data.entries.SeriesProgressMember
import com.slukhayka.audiobooks.data.entries.seriesProgress
import com.slukhayka.audiobooks.data.merge.MergeKey
import com.slukhayka.audiobooks.data.source.SourceRegistry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** A durable local event, not an instruction to import or start playback. */
data class SeriesPartArrival(val id: String, val seriesTitle: String, val part: Int, val workId: String)

/** A newly observed known voice for a Work present when its history was first observed. */
data class SeriesNarratorArrival(val id: String, val seriesTitle: String, val workId: String, val narrator: String)

/**
 * Q25: separate explicit local subscriptions to gaps and new known narrators. The existing
 * catalogue-refresh worker reconciles Room metadata only; this class performs no HTTP.
 * Resolving a gap and queuing its event share one committed preference value, so a
 * restart, duplicate Edition, repeated refresh or acknowledged event cannot notify twice.
 * Android posting and visible opt-in controls remain separate consumers of this outbox.
 */
class SeriesGapSubscriptions(context: Context, private val dao: AudiobookDao) {
    private val prefs = context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)
    private data class Subscription(val title: String, val token: String, val gaps: List<SeriesNumberGap>)
    private data class NarratorSubscription(val title: String, val token: String, val seen: Map<String, Set<String>>)
    private data class State(
        val subscriptions: List<Subscription> = emptyList(),
        val events: List<SeriesPartArrival> = emptyList(),
        val narratorSubscriptions: List<NarratorSubscription> = emptyList(),
        val narratorEvents: List<SeriesNarratorArrival> = emptyList()
    )

    private enum class Kind { NARRATORS, GAPS }

    // Register before dispatch, so withdrawal from any store also cancels a pending first opt-in.
    private suspend fun <T> optIn(
        seriesTitle: String,
        kind: Kind,
        baseline: suspend (String) -> T,
        commit: (State, String, T) -> Boolean
    ): Boolean {
        val title = seriesTitle.trim().takeIf { it.isNotEmpty() } ?: return false
        val attempt = Any()
        synchronized(lock) { pendingOptIns[attempt] = kind to title }
        try {
            return withContext(Dispatchers.IO) {
                val history = baseline(title)
                currentCoroutineContext().ensureActive()
                synchronized(lock) {
                    if (attempt !in pendingOptIns) return@synchronized false
                    commit(read(), title, history)
                }
            }
        } finally {
            synchronized(lock) { pendingOptIns.remove(attempt) }
        }
    }

    /** Independent consent: subscribing to gaps never subscribes to voices. Existing voices are history. */
    suspend fun subscribeNarrators(seriesTitle: String): Boolean =
        optIn(seriesTitle, Kind.NARRATORS, ::narrators) { state, title, voices ->
            if (state.narratorSubscriptions.any { it.title == title }) return@optIn true
            if (voices.isEmpty()) return@optIn false
            save(state.copy(narratorSubscriptions = state.narratorSubscriptions +
                NarratorSubscription(title, UUID.randomUUID().toString(), voices.mapValues { it.value.keys })))
            true
        }

    fun isNarratorSubscribed(seriesTitle: String): Boolean = synchronized(lock) {
        read().narratorSubscriptions.any { it.title == seriesTitle.trim() }
    }

    fun unsubscribeNarrators(seriesTitle: String) = synchronized(lock) {
        val title = seriesTitle.trim()
        pendingOptIns.values.removeAll { it == (Kind.NARRATORS to title) }
        val state = read()
        save(state.copy(narratorSubscriptions = state.narratorSubscriptions.filterNot { it.title == title },
            narratorEvents = state.narratorEvents.filterNot { it.seriesTitle == title }))
    }

    fun pendingNarratorArrivals(): List<SeriesNarratorArrival> = synchronized(lock) { read().narratorEvents }

    fun acknowledgeNarrator(eventId: String) = synchronized(lock) {
        val state = read()
        save(state.copy(narratorEvents = state.narratorEvents.filterNot { it.id == eventId }))
    }

    /** Idempotent while subscribed: an existing gap's history is never reset by another tap. */
    suspend fun subscribe(seriesTitle: String): Boolean =
        optIn(seriesTitle, Kind.GAPS, { seriesProgress(members(it)).gaps }) { state, title, gaps ->
            if (state.subscriptions.any { it.title == title }) return@optIn true
            if (gaps.isEmpty()) return@optIn false
            save(state.copy(subscriptions = state.subscriptions + Subscription(title, UUID.randomUUID().toString(), gaps)))
            true
        }

    fun isSubscribed(seriesTitle: String): Boolean = synchronized(lock) {
        read().subscriptions.any { it.title == seriesTitle.trim() }
    }

    /** Withdrawal removes pending personal events too. An in-flight scan cannot re-arm it. */
    fun unsubscribe(seriesTitle: String) = synchronized(lock) {
        val title = seriesTitle.trim()
        pendingOptIns.values.removeAll { it == (Kind.GAPS to title) }
        val state = read()
        save(state.copy(subscriptions = state.subscriptions.filterNot { it.title == title },
            events = state.events.filterNot { it.seriesTitle == title }))
    }

    fun pendingArrivals(): List<SeriesPartArrival> = synchronized(lock) { read().events }

    fun acknowledge(eventId: String) = synchronized(lock) {
        val state = read()
        save(state.copy(events = state.events.filterNot { it.id == eventId }))
    }

    fun clear() = synchronized(lock) {
        pendingOptIns.clear()
        check(prefs.edit().remove(KEY).commit())
    }

    /** Returns newly queued events only. Undelivered events also survive in [pendingArrivals]. */
    suspend fun reconcile(): List<SeriesPartArrival> = withContext(Dispatchers.IO) {
        val subscriptions = synchronized(lock) { read().subscriptions }
        val added = mutableListOf<SeriesPartArrival>()
        for (subscription in subscriptions) {
            // Exactly one Work must make the numeric claim. Conflicting positions or
            // multiple Works claiming the same number are not proof that this gap closed.
            val numbers = members(subscription.title).groupBy { it.workId }.mapNotNull { (workId, rows) ->
                rows.mapNotNull { it.position?.takeIf { number -> number > 0 } }.distinct().singleOrNull()
                    ?.let { it to workId }
            }.groupBy({ it.first }, { it.second }).mapNotNull { (part, works) ->
                works.distinct().singleOrNull()?.let { part to it }
            }.sortedBy { it.first }
            synchronized(lock) {
                val state = read()
                val current = state.subscriptions.firstOrNull { it.token == subscription.token } ?: return@synchronized
                var gaps = current.gaps
                val events = mutableListOf<SeriesPartArrival>()
                for ((part, workId) in numbers) {
                    if (gaps.none { part in it.first..it.last }) continue
                    events += SeriesPartArrival("${current.token}:$part", current.title, part, workId)
                    // Split ranges instead of expanding a potentially huge numeric gap.
                    gaps = gaps.flatMap { gap ->
                        if (part !in gap.first..gap.last) listOf(gap) else buildList {
                            if (part > gap.first) add(SeriesNumberGap(gap.first, part - 1))
                            if (part < gap.last) add(SeriesNumberGap(part + 1, gap.last))
                        }
                    }
                }
                if (events.isNotEmpty()) {
                    save(state.copy(subscriptions = state.subscriptions.map {
                        if (it.token == current.token) it.copy(gaps = gaps) else it
                    }, events = state.events + events))
                    added += events
                }
            }
        }
        reconcileNarrators()
        added
    }

    private suspend fun reconcileNarrators() {
        val subscriptions = synchronized(lock) { read().narratorSubscriptions }
        for (subscription in subscriptions) {
            val voices = narrators(subscription.title)
            currentCoroutineContext().ensureActive()
            synchronized(lock) {
                val state = read()
                val current = state.narratorSubscriptions.firstOrNull { it.token == subscription.token }
                    ?: return@synchronized
                val seen = current.seen.toMutableMap()
                val events = mutableListOf<SeriesNarratorArrival>()
                for ((workId, names) in voices) {
                    val previous = seen[workId]
                    // A newly discovered Work's existing voices are not new-voice arrivals.
                    if (previous != null) {
                        for ((key, name) in names) {
                            if (key !in previous) events += SeriesNarratorArrival(
                                "${current.token}:${workId.length}:$workId:$key", current.title, workId, name)
                        }
                    }
                    seen[workId] = previous.orEmpty() + names.keys
                }
                if (seen != current.seen) {
                    save(state.copy(narratorSubscriptions = state.narratorSubscriptions.map {
                        if (it.token == current.token) it.copy(seen = seen) else it
                    }, narratorEvents = state.narratorEvents + events))
                }
            }
        }
    }

    private suspend fun narrators(title: String): Map<String, Map<String, String>> {
        val workIds = members(title).map { it.workId }.filter { it.isNotBlank() }.distinct()
        val names = mutableMapOf<String, MutableMap<String, String>>()
        workIds.forEach { names[it] = linkedMapOf() }
        for (batch in workIds.chunked(400)) {
            val metadata = dao.catalogEditionMetadataForKeys(batch)
            val editions = metadata.map { it.editionId }.distinct().chunked(400)
                .flatMap { dao.getEditionsByIds(it) }.associateBy { it.id }
            for (row in metadata) {
                // Shared facet narratorId is opaque identity, never a claimed name.
                // Wait for named Edition evidence instead of notifying with that id.
                val name = editions[row.editionId]?.narrator?.trim().orEmpty()
                val key = MergeKey.normalizePerson(name)
                val placeholder = name.equals("YouTube", ignoreCase = true) ||
                    name.equals("4read Voice Narrator", ignoreCase = true) ||
                    SourceRegistry.ids().any { name.equals("$it narrator", ignoreCase = true) }
                if (key.isNotBlank() && !placeholder) names[row.workId]?.putIfAbsent(key, name)
            }
        }
        return names
    }

    private suspend fun members(title: String): List<SeriesProgressMember> {
        val positions = dao.seriesMembersForTitle(title).groupBy { it.workId }.mapValues { (_, rows) ->
            rows.map { it.position }.filter { it > 0 }.distinct().singleOrNull()
        }
        val owned = dao.libraryBooksForSeries(title).mapNotNull { row ->
            val id = row.workId?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            SeriesProgressMember(id, if (id in positions) positions[id] else row.seriesIndex, false)
        }
        return owned + dao.mirrorNeighboursForSeries(title, requireSource = true).map { work ->
            SeriesProgressMember(work.id, if (work.id in positions) positions[work.id] else work.seriesIndex, false)
        }
    }

    private fun read(): State {
        val raw = prefs.getString(KEY, null) ?: return State()
        return runCatching {
            val json = JSONObject(raw)
            val subscriptions = json.getJSONArray("subscriptions").let { rows -> (0 until rows.length()).map { i ->
                val row = rows.getJSONObject(i)
                Subscription(row.getString("title"), row.getString("token"), row.getJSONArray("gaps").let { gaps ->
                    (0 until gaps.length()).map { index -> gaps.getJSONArray(index).let {
                        SeriesNumberGap(it.getInt(0), it.getInt(1))
                    } }
                })
            } }
            val events = json.getJSONArray("events").let { rows -> (0 until rows.length()).map { i ->
                val row = rows.getJSONObject(i)
                SeriesPartArrival(row.getString("id"), row.getString("title"), row.getInt("part"), row.getString("work"))
            } }
            val narratorSubscriptions = json.optJSONArray("narratorSubscriptions")?.let { rows ->
                (0 until rows.length()).map { i ->
                    val row = rows.getJSONObject(i)
                    val seen = row.getJSONObject("seen")
                    NarratorSubscription(row.getString("title"), row.getString("token"),
                        seen.keys().asSequence().associateWith { work ->
                            seen.getJSONArray(work).let { values ->
                                (0 until values.length()).map { values.getString(it) }.toSet()
                            }
                        })
                }
            }.orEmpty()
            val narratorEvents = json.optJSONArray("narratorEvents")?.let { rows ->
                (0 until rows.length()).map { i -> rows.getJSONObject(i).let { row ->
                    SeriesNarratorArrival(row.getString("id"), row.getString("title"),
                        row.getString("work"), row.getString("narrator"))
                } }
            }.orEmpty()
            State(subscriptions, events, narratorSubscriptions, narratorEvents)
        }.getOrElse { State() }
    }

    private fun save(state: State) {
        val subscriptions = JSONArray()
        state.subscriptions.forEach { subscription ->
            val gaps = JSONArray()
            subscription.gaps.forEach { gaps.put(JSONArray().put(it.first).put(it.last)) }
            subscriptions.put(JSONObject().put("title", subscription.title).put("token", subscription.token).put("gaps", gaps))
        }
        val events = JSONArray()
        state.events.forEach { events.put(JSONObject().put("id", it.id).put("title", it.seriesTitle).put("part", it.part).put("work", it.workId)) }
        val narratorSubscriptions = JSONArray()
        state.narratorSubscriptions.forEach { subscription ->
            val seen = JSONObject()
            subscription.seen.forEach { (work, names) -> seen.put(work, JSONArray(names.toList())) }
            narratorSubscriptions.put(JSONObject().put("title", subscription.title).put("token", subscription.token).put("seen", seen))
        }
        val narratorEvents = JSONArray()
        state.narratorEvents.forEach { event -> narratorEvents.put(JSONObject().put("id", event.id)
            .put("title", event.seriesTitle).put("work", event.workId).put("narrator", event.narrator)) }
        check(prefs.edit().putString(KEY, JSONObject().put("subscriptions", subscriptions).put("events", events)
            .put("narratorSubscriptions", narratorSubscriptions).put("narratorEvents", narratorEvents).toString()).commit())
    }

    private companion object {
        val lock = Any()
        // Only active opt-ins live here; withdrawal invalidates their identity
        // across instances without retaining generations for every former title.
        val pendingOptIns = mutableMapOf<Any, Pair<Kind, String>>()
        const val FILE = "series_gap_subscriptions"
        const val KEY = "state"
    }
}
