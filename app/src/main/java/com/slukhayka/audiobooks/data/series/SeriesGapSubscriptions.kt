package com.slukhayka.audiobooks.data.series

import android.content.Context
import com.slukhayka.audiobooks.data.db.AudiobookDao
import com.slukhayka.audiobooks.data.entries.SeriesNumberGap
import com.slukhayka.audiobooks.data.entries.SeriesProgressMember
import com.slukhayka.audiobooks.data.entries.seriesProgress
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** A durable local event, not an instruction to import or start playback. */
data class SeriesPartArrival(val id: String, val seriesTitle: String, val part: Int, val workId: String)

/**
 * Q25: explicit local subscriptions to gaps already known at opt-in. The existing
 * catalogue-refresh worker reconciles Room metadata only; this class performs no HTTP.
 * Resolving a gap and queuing its event share one committed preference value, so a
 * restart, duplicate Edition, repeated refresh or acknowledged event cannot notify twice.
 * Android posting and visible opt-in controls remain separate consumers of this outbox.
 */
class SeriesGapSubscriptions(context: Context, private val dao: AudiobookDao) {
    private val prefs = context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)
    private data class Subscription(val title: String, val token: String, val gaps: List<SeriesNumberGap>)
    private data class State(val subscriptions: List<Subscription> = emptyList(), val events: List<SeriesPartArrival> = emptyList())

    /** Idempotent while subscribed: an existing gap's history is never reset by another tap. */
    suspend fun subscribe(seriesTitle: String): Boolean = withContext(Dispatchers.IO) {
        val title = seriesTitle.trim().takeIf { it.isNotEmpty() } ?: return@withContext false
        val gaps = seriesProgress(members(title)).gaps
        synchronized(lock) {
            val state = read()
            if (state.subscriptions.any { it.title == title }) return@synchronized true
            if (gaps.isEmpty()) return@synchronized false
            save(state.copy(subscriptions = state.subscriptions + Subscription(title, UUID.randomUUID().toString(), gaps)))
            true
        }
    }

    fun isSubscribed(seriesTitle: String): Boolean = synchronized(lock) {
        read().subscriptions.any { it.title == seriesTitle.trim() }
    }

    /** Withdrawal removes pending personal events too. An in-flight scan cannot re-arm it. */
    fun unsubscribe(seriesTitle: String) = synchronized(lock) {
        val title = seriesTitle.trim()
        val state = read()
        save(state.copy(subscriptions = state.subscriptions.filterNot { it.title == title },
            events = state.events.filterNot { it.seriesTitle == title }))
    }

    fun pendingArrivals(): List<SeriesPartArrival> = synchronized(lock) { read().events }

    fun acknowledge(eventId: String) = synchronized(lock) {
        val state = read()
        save(state.copy(events = state.events.filterNot { it.id == eventId }))
    }

    fun clear() = synchronized(lock) { check(prefs.edit().remove(KEY).commit()) }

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
        added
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
            State(subscriptions, events)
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
        check(prefs.edit().putString(KEY, JSONObject().put("subscriptions", subscriptions).put("events", events).toString()).commit())
    }

    private companion object {
        val lock = Any()
        const val FILE = "series_gap_subscriptions"
        const val KEY = "state"
    }
}
