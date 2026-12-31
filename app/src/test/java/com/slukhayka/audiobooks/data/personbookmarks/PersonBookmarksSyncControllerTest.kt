package com.slukhayka.audiobooks.data.personbookmarks

import android.content.Context
import androidx.room.Room
import com.slukhayka.audiobooks.data.db.AudiobookDatabase
import com.slukhayka.audiobooks.data.db.PersonBookmarkEntity
import com.slukhayka.audiobooks.data.db.PersonRole
import com.slukhayka.audiobooks.data.db.PersonBookmarkKey
import com.slukhayka.audiobooks.data.identity.FakeListenerIdentity
import com.slukhayka.audiobooks.data.identity.ListenerIdentity
import com.slukhayka.audiobooks.data.identity.ListenerProfile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** #404 — Room local truth plus a Firebase-free wire fake. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = android.app.Application::class)
class PersonBookmarksSyncControllerTest {
    private lateinit var database: AudiobookDatabase
    private lateinit var bookmarks: PersonBookmarks

    private class FakeStore : PersonBookmarksSyncStore {
        val remote = linkedMapOf<String, Map<String, Any>>()
        val writes = mutableListOf<Pair<String, Map<String, Any>>>()
        val deletes = mutableListOf<String>()

        var offline = false
        override suspend fun fetch(uid: String): List<Map<String, Any>> {
            check(!offline) { "offline" }
            return remote.values.filter { it["uid"] == uid }
        }

        override suspend fun write(documentId: String, fields: Map<String, Any>): Boolean {
            writes += documentId to fields
            return true
        }

        override suspend fun delete(documentId: String): Boolean {
            deletes += documentId
            return true
        }
    }

    private class LocalOnlyIdentity : ListenerIdentity {
        override suspend fun ensure() = ListenerProfile("local-offline", "Слухач")
        override suspend fun current(): ListenerProfile? = null
        override suspend fun setNickname(nickname: String) = Unit
        override suspend fun recoveryCode(): String? = null
        override suspend fun restoreFromCode(code: String): ListenerProfile? = null
    }

    private class PendingDeletes : PendingPersonBookmarkDeletes {
        private val values = linkedSetOf<Pair<String, String>>()
        private val scoped = mutableMapOf<String, MutableSet<Pair<String, String>>>()
        override fun keys(uid: String): Set<Pair<String, String>> = scoped[uid].orEmpty().toSet()
        override fun add(uid: String, kind: String, personId: String) { scoped.getOrPut(uid) { linkedSetOf() }.add(kind to personId) }
        override fun remove(uid: String, kind: String, personId: String) { scoped[uid]?.remove(kind to personId) }
        override fun keys(): Set<Pair<String, String>> = values.toSet()
        override fun add(kind: String, personId: String) { values += kind to personId }
        override fun remove(kind: String, personId: String) { values -= kind to personId }
    }

    @Before
    fun setUp() {
        val context: Context = androidx.test.core.app.ApplicationProvider.getApplicationContext()
        database = Room.inMemoryDatabaseBuilder(context, AudiobookDatabase::class.java)
            .allowMainThreadQueries().build()
        bookmarks = PersonBookmarks(database.audiobookDao(), Dispatchers.Unconfined)
    }

    @After
    fun tearDown() = database.close()

    @Test
    fun `newer remote bookmark wins the LWW merge including notification choice`() = runBlocking {
        val identity = FakeListenerIdentity(kotlin.random.Random(1))
        val store = FakeStore()
        val person = bookmarks.identity(PersonRole.AUTHOR, "Леся Українка")
        bookmarks.toggle(person, nowMs = 100L)
        database.audiobookDao().upsertPersonBookmark(bookmarks.allBookmarks().first().single().copy(
            lastSeenAt = 150L, lastNotifiedAt = 140L, lastNotifiedCount = 3
        ))
        val uid = identity.ensure().uid
        store.remote[PersonBookmarksSyncCodec.documentId(uid, person.role.storageValue, person.id)] = mapOf(
            "uid" to uid, "kind" to person.role.storageValue, "personId" to person.id,
            "displayName" to "Леся Українка", "notifyEnabled" to false, "updatedAt" to 200L
        )

        PersonBookmarksSyncController(bookmarks, identity, store).sync()

        val merged = bookmarks.allBookmarks().first().single()
        assertFalse(merged.notifyEnabled)
        assertEquals(200L, merged.updatedAt)
        assertEquals(150L, merged.lastSeenAt)
        assertEquals(140L, merged.lastNotifiedAt)
        assertEquals(3, merged.lastNotifiedCount)
        assertTrue(store.writes.isEmpty())
    }

    @Test
    fun `local bookmark is pushed and explicit removal becomes a remote delete`() = runBlocking {
        val identity = FakeListenerIdentity(kotlin.random.Random(2))
        val store = FakeStore()
        val person = bookmarks.identity(PersonRole.NARRATOR, "Петро Бойко")
        bookmarks.toggle(person, nowMs = 100L)
        val controller = PersonBookmarksSyncController(bookmarks, identity, store)

        controller.sync()
        controller.remove(person.role.storageValue, person.id)

        val uid = identity.ensure().uid
        val documentId = PersonBookmarksSyncCodec.documentId(uid, person.role.storageValue, person.id)
        assertEquals(documentId, store.writes.single().first)
        assertEquals(true, store.writes.single().second["notifyEnabled"])
        assertEquals(listOf(documentId), store.deletes)
    }

    @Test
    fun `local-only identity leaves its bookmarks and network untouched`() = runBlocking {
        val store = FakeStore()
        bookmarks.toggleAuthor("Іван Франко", nowMs = 100L)

        PersonBookmarksSyncController(bookmarks, LocalOnlyIdentity(), store).sync()

        assertTrue(store.writes.isEmpty())
        assertTrue(store.deletes.isEmpty())
        assertEquals(1, bookmarks.allBookmarks().first().size)
    }

    @Test
    fun `offline explicit delete is queued and cannot resurrect from remote`() = runBlocking {
        val identity = FakeListenerIdentity(kotlin.random.Random(3))
        val store = FakeStore()
        val pending = PendingDeletes()
        val person = bookmarks.identity(PersonRole.AUTHOR, "Ольга Кобилянська")
        val uid = identity.ensure().uid
        val documentId = PersonBookmarksSyncCodec.documentId(uid, person.role.storageValue, person.id)
        store.remote[documentId] = mapOf(
            "uid" to uid, "kind" to person.role.storageValue, "personId" to person.id,
            "displayName" to person.displayName, "notifyEnabled" to true, "updatedAt" to 200L
        )
        val controller = PersonBookmarksSyncController(bookmarks, identity, store, pending)
        // Simulate unavailable Firestore for the initial explicit removal.
        val offlineStore = object : PersonBookmarksSyncStore by store {
            override suspend fun remove(uid: String, kind: String, personId: String) = false
        }
        val offlineController = PersonBookmarksSyncController(bookmarks, identity, offlineStore, pending)

        // The local source of truth removes the bookmark before its best-effort
        // cloud mutation is queued. A stale remote response must not add it
        // back while that removal is still pending.
        assertTrue(bookmarks.toggle(person, nowMs = 100L))
        assertFalse(bookmarks.toggle(person, nowMs = 101L))
        assertEquals(null, database.audiobookDao().getPersonBookmark(person.role.storageValue, person.id))
        offlineController.remove(person.role.storageValue, person.id)
        assertTrue(pending.keys(uid).contains(person.role.storageValue to person.id))
        controller.sync()

        assertEquals(null, database.audiobookDao().getPersonBookmark(person.role.storageValue, person.id))
        assertTrue(store.deletes.contains(documentId))
        assertTrue(pending.keys(uid).isEmpty())
    }
    private class SwitchingIdentity : ListenerIdentity by FakeListenerIdentity() {
        var profile = ListenerProfile("account-a", "A")
        override suspend fun ensure() = profile
        override suspend fun current() = profile
        fun switchAccount() { profile = ListenerProfile("account-b", "B") }
    }

    @Test
    fun `a failed fetch must not upload over an unread cloud version`() = runBlocking {
        val remote = FakeStore().apply { offline = true }
        bookmarks.toggleAuthor("Леся Українка", nowMs = 100L)
        PersonBookmarksSyncController(bookmarks, SwitchingIdentity(), remote).sync()
        assertTrue(remote.writes.isEmpty())
    }

    @Test
    fun `a pull cannot reverse concurrent removals or notification edits`() = runBlocking {
        val pending = PendingDeletes()
        val removed = bookmarks.identity(PersonRole.AUTHOR, "Леся Українка")
        val changed = bookmarks.identity(PersonRole.AUTHOR, "Іван Франко")
        val queued = bookmarks.identity(PersonRole.AUTHOR, "Ольга Кобилянська")
        bookmarks.toggle(removed, 100L)
        bookmarks.toggle(changed, 100L)
        val remote = object : PersonBookmarksSyncStore by FakeStore() {
            override suspend fun pull(uid: String): List<RemotePersonBookmark> {
                bookmarks.toggle(removed, 120L)
                bookmarks.setNotifyEnabled(PersonBookmarkKey(changed.role, changed.id), false, 120L)
                pending.add(uid, queued.role.storageValue, queued.id)
                return listOf(removed, changed, queued).map {
                    RemotePersonBookmark(it.role.storageValue, it.id, it.displayName, true, 200L)
                }
            }
        }
        PersonBookmarksSyncController(bookmarks, SwitchingIdentity(), remote, pending).sync()
        val remaining = bookmarks.allBookmarks().first().single()
        assertEquals(changed.id, remaining.id)
        assertFalse(remaining.notifyEnabled)
        assertEquals(120L, remaining.updatedAt)
    }

    @Test
    fun `account switch during pull cannot import or upload old account bookmarks`() = runBlocking {
        val identity = SwitchingIdentity()
        bookmarks.toggleAuthor("Локальний автор", nowMs = 100L)
        val backing = FakeStore()
        val remote = object : PersonBookmarksSyncStore by backing {
            override suspend fun pull(uid: String): List<RemotePersonBookmark> {
                val person = bookmarks.identity(PersonRole.AUTHOR, "Чужий автор")
                val row = checkNotNull(PersonBookmarksSyncCodec.fromDocument(mapOf(
                    "uid" to uid, "kind" to person.role.storageValue, "personId" to person.id,
                    "displayName" to person.displayName, "notifyEnabled" to true, "updatedAt" to 200L)))
                identity.switchAccount()
                return listOf(row)
            }
        }
        PersonBookmarksSyncController(bookmarks, identity, remote).sync()
        assertEquals(1, bookmarks.allBookmarks().first().size)
        assertEquals("Локальний автор", bookmarks.allBookmarks().first().single().displayName)
        assertTrue(backing.writes.isEmpty())
    }

    @Test
    fun `account switch during delete retains pending removal and stops later handoffs`() = runBlocking {
        val identity = SwitchingIdentity()
        val backing = FakeStore()
        val pending = PendingDeletes().apply { add("account-a", PersonRole.AUTHOR.storageValue, "first"); add("account-a", PersonRole.AUTHOR.storageValue, "second") }
        val remote = object : PersonBookmarksSyncStore by backing {
            override suspend fun remove(uid: String, kind: String, personId: String): Boolean {
                backing.remove(uid, kind, personId)
                identity.switchAccount()
                return true
            }
        }
        PersonBookmarksSyncController(bookmarks, identity, remote, pending).sync()
        assertEquals(1, backing.deletes.size)
        assertEquals(2, pending.keys("account-a").size)
        assertTrue(backing.writes.isEmpty())
    }

    @Test
    fun `restart under B never sends A deletes and returning to A resumes only A queue`() = runBlocking {
        val context: Context = androidx.test.core.app.ApplicationProvider.getApplicationContext()
        context.getSharedPreferences("person_bookmark_pending_deletes", Context.MODE_PRIVATE).edit().clear().commit()
        val identity = SwitchingIdentity()
        var pending = SharedPreferencesPendingPersonBookmarkDeletes(context)
        pending.add(PersonRole.AUTHOR.storageValue, "legacy")
        val store = FakeStore()
        val offline = object : PersonBookmarksSyncStore by store {
            override suspend fun remove(uid: String, kind: String, personId: String) = false
        }
        PersonBookmarksSyncController(bookmarks, identity, offline, pending).remove(PersonRole.AUTHOR.storageValue, "owned-a")
        identity.switchAccount()
        pending = SharedPreferencesPendingPersonBookmarkDeletes(context)
        PersonBookmarksSyncController(bookmarks, identity, store, pending).sync()
        assertTrue(store.deletes.isEmpty())
        assertEquals(setOf(PersonRole.AUTHOR.storageValue to "owned-a"), pending.keys("account-a"))
        identity.profile = ListenerProfile("account-a", "A")
        PersonBookmarksSyncController(bookmarks, identity, store, pending).sync()
        assertEquals(listOf(PersonBookmarksSyncCodec.documentId("account-a", PersonRole.AUTHOR.storageValue, "owned-a")), store.deletes)
        assertTrue(pending.keys("account-a").isEmpty())
        assertEquals(setOf(PersonRole.AUTHOR.storageValue to "legacy"), pending.keys())
        PersonBookmarksSyncController(bookmarks, identity, store, SharedPreferencesPendingPersonBookmarkDeletes(context)).sync()
        assertEquals(1, store.deletes.size)
    }

    @Test
    fun `cancelled identity lookup preserves unowned removal across restart without dispatching it`() = runBlocking {
        val context: Context = androidx.test.core.app.ApplicationProvider.getApplicationContext()
        context.getSharedPreferences("person_bookmark_pending_deletes", Context.MODE_PRIVATE).edit().clear().commit()
        val owner = SwitchingIdentity()
        val person = bookmarks.identity(PersonRole.AUTHOR, "Видалений автор")
        val pending = SharedPreferencesPendingPersonBookmarkDeletes(context)
        val cancelled = object : ListenerIdentity by owner {
            override suspend fun ensure(): ListenerProfile = throw kotlinx.coroutines.CancellationException("lookup cancelled")
        }
        try {
            PersonBookmarksSyncController(bookmarks, cancelled, FakeStore(), pending)
                .remove(person.role.storageValue, person.id)
            org.junit.Assert.fail("Expected cancellation")
        } catch (_: kotlinx.coroutines.CancellationException) { }
        val restarted = SharedPreferencesPendingPersonBookmarkDeletes(context)
        assertEquals(setOf(person.role.storageValue to person.id), restarted.keys())
        assertTrue(restarted.keys("account-a").isEmpty())
        val remote = FakeStore()
        remote.remote[PersonBookmarksSyncCodec.documentId("account-a", person.role.storageValue, person.id)] = mapOf(
            "uid" to "account-a", "kind" to person.role.storageValue, "personId" to person.id,
            "displayName" to person.displayName, "notifyEnabled" to true, "updatedAt" to 200L)
        PersonBookmarksSyncController(bookmarks, owner, remote, restarted).sync()
        assertTrue(bookmarks.allBookmarks().first().isEmpty())
        assertTrue(remote.deletes.isEmpty())
        assertTrue(remote.writes.isEmpty())
        assertEquals(setOf(person.role.storageValue to person.id), restarted.keys())
    }

}
