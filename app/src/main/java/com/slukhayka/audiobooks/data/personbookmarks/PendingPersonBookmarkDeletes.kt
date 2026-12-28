package com.slukhayka.audiobooks.data.personbookmarks

import android.content.Context
import com.slukhayka.audiobooks.data.db.PersonRole

/** Durable local-first queue for explicit bookmark removals (#404). */
interface PendingPersonBookmarkDeletes {
    fun keys(): Set<Pair<String, String>>
    fun add(kind: String, personId: String)
    fun remove(kind: String, personId: String)
    fun keys(uid: String): Set<Pair<String, String>>
    fun add(uid: String, kind: String, personId: String)
    fun remove(uid: String, kind: String, personId: String)
}

object NoopPendingPersonBookmarkDeletes : PendingPersonBookmarkDeletes {
    override fun keys(): Set<Pair<String, String>> = emptySet()
    override fun add(kind: String, personId: String) = Unit
    override fun remove(kind: String, personId: String) = Unit
    override fun keys(uid: String): Set<Pair<String, String>> = emptySet()
    override fun add(uid: String, kind: String, personId: String) = Unit
    override fun remove(uid: String, kind: String, personId: String) = Unit
}

class SharedPreferencesPendingPersonBookmarkDeletes(context: Context) : PendingPersonBookmarkDeletes {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    // Legacy removals have no known owner. Never dispatch them to a guessed account.
    override fun keys() = read(KEYS)
    override fun add(kind: String, personId: String) = update(KEYS) { it + encode(kind, personId) }
    override fun remove(kind: String, personId: String) = update(KEYS) { it - encode(kind, personId) }

    private fun scopedKey(uid: String) = "account:${uid.length}:$uid"
    override fun keys(uid: String) = read(scopedKey(uid))

    private fun read(key: String) =
        prefs.getStringSet(key, emptySet()).orEmpty().mapNotNull { encoded ->
            val split = encoded.indexOf(SEPARATOR)
            if (split <= 0) return@mapNotNull null
            val kind = encoded.take(split)
            val id = encoded.drop(split + 1)
            if (PersonRole.fromStorage(kind) == null || id.isBlank()) null else kind to id
        }.toSet()

    override fun add(uid: String, kind: String, personId: String) = update(scopedKey(uid)) { it + encode(kind, personId) }
    override fun remove(uid: String, kind: String, personId: String) = update(scopedKey(uid)) { it - encode(kind, personId) }

    private fun update(key: String, transform: (Set<String>) -> Set<String>) = synchronized(prefs) {
        prefs.edit().putStringSet(key, transform(prefs.getStringSet(key, emptySet()).orEmpty())).apply()
    }

    private fun encode(kind: String, id: String) = "$kind$SEPARATOR$id"

    private companion object {
        const val PREFS_NAME = "person_bookmark_pending_deletes"
        const val KEYS = "keys"
        const val SEPARATOR = "|"
    }
}
